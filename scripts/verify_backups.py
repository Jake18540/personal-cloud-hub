#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Non-destructive integrity verification for daily database/config backup archives."""

from __future__ import annotations

import argparse
from datetime import datetime
import gzip
import json
import os
import re
import sqlite3
import tarfile
import tempfile
import time
from typing import Any

DEFAULT_BACKUP_DIR = "/data/backups/database"
DEFAULT_STATUS_OUTPUT = "/var/lib/liukoushui/backup_verify.json"
DEFAULT_VANBLOG_TENANTS_DIR = "/data/apps"

EXPECTED_BACKUPS: tuple[tuple[str, str], ...] = (
    ("halo", "Halo 博客"),
    ("vanblog", "VanBlog 博客"),
    ("vikunja", "Vikunja 待办"),
    ("memos", "Memos 便签"),
    ("aigateway", "AI Gateway"),
    ("kuma", "Uptime Kuma"),
    ("magpie", "Magpie"),
    ("vaultwarden", "Vaultwarden"),
)


def discover_tenant_backups(tenants_dir: str = DEFAULT_VANBLOG_TENANTS_DIR) -> tuple[tuple[str, str], ...]:
    """动态枚举活跃多租户 VanBlog SQLite 数据库（#124）。"""
    found: list[tuple[str, str]] = []
    if not tenants_dir or not os.path.isdir(tenants_dir):
        return ()
    try:
        for name in sorted(os.listdir(tenants_dir)):
            if not name.startswith("vanblog-"):
                continue
            tenant = name[len("vanblog-"):]
            if not re.match(r"^[A-Za-z0-9._-]+$", tenant):
                continue
            db_path = os.path.join(tenants_dir, name, "data", "vanblog.db")
            if os.path.isfile(db_path):
                found.append((f"vanblog_tenant_{tenant}", f"VanBlog 租户({tenant})"))
    except OSError:
        return ()
    return tuple(found)


def write_json_atomic(output_path: str, payload: dict[str, Any]) -> None:
    parent_dir = os.path.dirname(os.path.abspath(output_path))
    os.makedirs(parent_dir, exist_ok=True)
    tmp_path = f"{output_path}.tmp.{os.getpid()}"
    with open(tmp_path, "w", encoding="utf-8") as fh:
        json.dump(payload, fh, ensure_ascii=False, indent=2)
        fh.write("\n")
    os.chmod(tmp_path, 0o644)
    os.replace(tmp_path, output_path)


def verify_sqlite_gz(archive_path: str) -> tuple[bool, str]:
    try:
        with tempfile.TemporaryDirectory(prefix="verify_sqlite_") as tmpdir:
            db_path = os.path.join(tmpdir, "candidate.db")
            with gzip.open(archive_path, "rb") as src, open(db_path, "wb") as dst:
                while True:
                    chunk = src.read(1024 * 1024)
                    if not chunk:
                        break
                    dst.write(chunk)
            if os.path.getsize(db_path) == 0:
                return False, "decompressed SQLite database is empty"
            conn = sqlite3.connect(db_path)
            try:
                rows = conn.execute("PRAGMA integrity_check;").fetchall()
            finally:
                conn.close()
            values = [str(r[0]).strip().lower() for r in rows if r]
            if values == ["ok"]:
                return True, "PRAGMA integrity_check: ok"
            return False, f"integrity_check failed: {'; '.join(values[:3]) or 'empty result'}"
    except Exception as exc:
        return False, f"sqlite verify error: {exc}"


def verify_sql_gz(archive_path: str) -> tuple[bool, str]:
    try:
        total_bytes = 0
        tail = b""
        with gzip.open(archive_path, "rb") as gz:
            while True:
                chunk = gz.read(1024 * 1024)
                if not chunk:
                    break
                total_bytes += len(chunk)
                tail = (tail + chunk)[-4096:]
        if total_bytes == 0:
            return False, "decompressed SQL dump is empty"
        tail_text = tail.decode("utf-8", errors="ignore")
        if "Dump completed" in tail_text:
            return True, "gzip CRC & Dump completed verified"
        return False, "missing 'Dump completed' footer"
    except Exception as exc:
        return False, f"sql.gz verify error: {exc}"


def verify_tar_gz(archive_path: str) -> tuple[bool, str]:
    try:
        with tarfile.open(archive_path, "r:gz") as tf:
            members = tf.getmembers()
            if not members:
                return False, "tar archive has no members"
            return True, f"tar.gz verified ({len(members)} entries)"
    except Exception as exc:
        return False, f"tar.gz verify error: {exc}"


def verify_archive_file(archive_path: str) -> tuple[bool, str]:
    lower = archive_path.lower()
    if lower.endswith(".db.gz"):
        return verify_sqlite_gz(archive_path)
    if lower.endswith(".sql.gz"):
        return verify_sql_gz(archive_path)
    if lower.endswith(".tar.gz"):
        return verify_tar_gz(archive_path)
    return False, f"unsupported backup format: {os.path.basename(archive_path)}"


def select_latest_backups(
    backup_dir: str,
    expected_backups: tuple[tuple[str, str], ...] = EXPECTED_BACKUPS,
) -> dict[str, str]:
    pattern = re.compile(r"^([A-Za-z0-9._-]+?)_(backup|keys)_(\d{8}_\d{6})\.")
    candidates: dict[str, list[tuple[int, int, str, str]]] = {}
    if os.path.isdir(backup_dir):
        with os.scandir(backup_dir) as entries:
            for entry in entries:
                if not entry.is_file(follow_symlinks=False):
                    continue
                match = pattern.match(entry.name)
                if not match:
                    continue
                prefix, kind, ts_part = match.groups()
                stat = entry.stat(follow_symlinks=False)
                if stat.st_size <= 0:
                    continue
                kind_rank = 1 if kind == "backup" else 0
                candidates.setdefault(prefix, []).append(
                    (kind_rank, int(stat.st_mtime), ts_part, entry.path)
                )

    selected: dict[str, str] = {}
    for prefix, _ in expected_backups:
        matches = candidates.get(prefix, [])
        if matches:
            matches.sort(reverse=True)
            selected[prefix] = matches[0][3]
    return selected


def run_backup_verification(
    backup_dir: str = DEFAULT_BACKUP_DIR,
    now_epoch: int | None = None,
    expected_backups: tuple[tuple[str, str], ...] | None = None,
    tenants_dir: str | None = None,
) -> dict[str, Any]:
    checked_epoch = int(now_epoch if now_epoch is not None else time.time())
    checked_at = datetime.fromtimestamp(checked_epoch).strftime("%Y-%m-%d %H:%M")
    tenant_entries = discover_tenant_backups(tenants_dir) if tenants_dir is not None else ()
    effective_expected = (
        expected_backups
        if expected_backups is not None
        else (EXPECTED_BACKUPS + tenant_entries)
    )
    selected = select_latest_backups(backup_dir=backup_dir, expected_backups=effective_expected)

    items: list[dict[str, Any]] = []
    tenant_items: list[dict[str, Any]] = []
    passed_count = 0
    failed_names: list[str] = []

    for prefix, label in effective_expected:
        path = selected.get(prefix)
        if not path:
            failed_names.append(prefix)
            entry = {
                "name": prefix,
                "label": label,
                "file_name": None,
                "ok": False,
                "detail": "未找到有效备份文件",
            }
            items.append(entry)
            if prefix.startswith("vanblog_tenant_"):
                tenant_items.append(entry)
            continue

        ok, detail = verify_archive_file(path)
        if ok:
            passed_count += 1
        else:
            failed_names.append(prefix)
        entry = {
            "name": prefix,
            "label": label,
            "file_name": os.path.basename(path),
            "ok": ok,
            "detail": detail,
        }
        items.append(entry)
        if prefix.startswith("vanblog_tenant_"):
            tenant_items.append(entry)

    total_count = len(effective_expected)
    return {
        "checked_epoch": checked_epoch,
        "checked_at": checked_at,
        "passed": passed_count == total_count and total_count > 0,
        "passed_count": passed_count,
        "total_count": total_count,
        "failed_names": failed_names,
        "items": items,
        "tenant_backups": tenant_items,
    }


def main() -> int:
    parser = argparse.ArgumentParser(description="Verify database backup archive recoverability")
    parser.add_argument("--backup-dir", default=DEFAULT_BACKUP_DIR, help="Database backup directory")
    parser.add_argument("--status-output", default=DEFAULT_STATUS_OUTPUT, help="Verification status JSON path")
    parser.add_argument("--tenants-dir", default=os.environ.get("VANBLOG_TENANTS_DIR", DEFAULT_VANBLOG_TENANTS_DIR), help="Tenant VanBlog parent directory")
    args = parser.parse_args()

    result = run_backup_verification(backup_dir=args.backup_dir, tenants_dir=args.tenants_dir)
    write_json_atomic(args.status_output, result)
    print(
        f"[verify_backups] passed={result['passed']} "
        f"({result['passed_count']}/{result['total_count']})"
    )
    return 0 if result["passed"] else 1


if __name__ == "__main__":
    raise SystemExit(main())
