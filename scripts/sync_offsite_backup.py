#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Offsite cold backup sync via rclone with fail-soft telemetry JSON status."""

from __future__ import annotations

import argparse
from datetime import datetime
import json
import os
import re
import shutil
import subprocess
import time
from typing import Any, Callable

DEFAULT_BACKUP_DIR = "/data/backups/database"
DEFAULT_STATUS_OUTPUT = "/var/lib/liukoushui/offsite_backup.json"
DEFAULT_CONFIG_PATH = "/etc/liukoushui/offsite_backup.conf"
DEFAULT_DEST_PATH = "liukoushui-backups/database"
DEFAULT_RETENTION_DAYS = 30

REMOTE_NAME_RE = re.compile(r"^[A-Za-z0-9][A-Za-z0-9._-]*$")
SECRET_SANITIZE_RE = re.compile(
    r"(tk_[0-9a-fA-F]{20,}|sk-[A-Za-z0-9_-]{20,}|pat_[A-Za-z0-9._-]{20,}|ya29\.[A-Za-z0-9._-]+|Bearer\s+\S+|(?:access_token|refresh_token|client_secret)=\S+)",
    re.IGNORECASE,
)


def validate_remote_name(remote: str) -> str | None:
    clean = (remote or "").strip().rstrip(":")
    if not clean or not REMOTE_NAME_RE.match(clean):
        return None
    return clean


def validate_dest_subpath(dest_subpath: str) -> str | None:
    clean = (dest_subpath or "").strip().strip("/")
    if not clean or clean.startswith("-"):
        return None
    if any(ch.isspace() or ord(ch) < 32 for ch in clean):
        return None
    parts = clean.split("/")
    if any(p in ("", ".", "..") for p in parts):
        return None
    return clean


def write_json_atomic(output_path: str, payload: dict[str, Any]) -> None:
    parent_dir = os.path.dirname(os.path.abspath(output_path))
    os.makedirs(parent_dir, exist_ok=True)
    tmp_path = f"{output_path}.tmp.{os.getpid()}"
    with open(tmp_path, "w", encoding="utf-8") as fh:
        json.dump(payload, fh, ensure_ascii=False, indent=2)
        fh.write("\n")
    os.chmod(tmp_path, 0o644)
    os.replace(tmp_path, output_path)


def sanitize_error_summary(raw_text: str, max_len: int = 180) -> str:
    cleaned = SECRET_SANITIZE_RE.sub("***REDACTED***", raw_text or "")
    lines = [line.strip() for line in cleaned.splitlines() if line.strip()]
    summary = lines[-1] if lines else ""
    if len(summary) > max_len:
        summary = summary[: max_len - 3] + "..."
    return summary


def load_offsite_config(config_path: str = DEFAULT_CONFIG_PATH) -> dict[str, str]:
    cfg: dict[str, str] = {}
    if os.path.isfile(config_path):
        try:
            with open(config_path, "r", encoding="utf-8") as fh:
                for raw_line in fh:
                    line = raw_line.strip()
                    if not line or line.startswith("#") or "=" not in line:
                        continue
                    key, val = line.split("=", 1)
                    cfg[key.strip()] = val.strip().strip('"').strip("'")
        except OSError:
            pass
    for env_key in ("RCLONE_OFFSITE_REMOTE", "RCLONE_OFFSITE_DEST", "OFFSITE_RETENTION_DAYS"):
        if os.environ.get(env_key):
            cfg[env_key] = os.environ[env_key].strip()
    return cfg


def resolve_target_remote(
    configured_remote: str | None,
    rclone_bin: str | None,
    run_fn: Callable[..., subprocess.CompletedProcess[str]] = subprocess.run,
) -> tuple[str | None, bool, str | None]:
    """Return (remote_name, is_configured, error_summary)."""
    if configured_remote is not None and configured_remote.strip():
        clean_remote = validate_remote_name(configured_remote)
        if not clean_remote:
            return None, True, f"非法 rclone 远端名称: {sanitize_error_summary(configured_remote)}"
        return clean_remote, True, None
    if not rclone_bin:
        return None, False, "rclone binary not installed"

    try:
        proc = run_fn(
            [rclone_bin, "listremotes", "--long"],
            capture_output=True,
            text=True,
            timeout=10,
            check=False,
        )
    except Exception as exc:
        return None, False, sanitize_error_summary(str(exc))

    if proc.returncode != 0:
        return None, False, sanitize_error_summary(proc.stderr or proc.stdout)

    remotes: list[tuple[str, str]] = []
    for line in proc.stdout.splitlines():
        if ":" not in line:
            continue
        name, _, rtype = line.partition(":")
        name = name.strip()
        rtype = rtype.strip().lower()
        if name:
            remotes.append((name, rtype))

    if not remotes:
        return None, False, None

    # Prefer dedicated encrypted (crypt) remotes for automatic activation.
    # Legacy unconfigured OAuth remotes (e.g. dormant gdrive:) require explicit opt-in via config/env.
    crypt_remote = next((name for name, rtype in remotes if rtype == "crypt"), None)
    if crypt_remote:
        return crypt_remote, True, None
    legacy_names = ", ".join(name for name, _ in remotes)
    return (
        None,
        False,
        f"未启用异地冷备（检测到未纳管远端 {legacy_names}，可在 /etc/liukoushui/offsite_backup.conf 指定）",
    )


def sync_offsite_backups(
    backup_dir: str = DEFAULT_BACKUP_DIR,
    dest_subpath: str = DEFAULT_DEST_PATH,
    retention_days: int = DEFAULT_RETENTION_DAYS,
    configured_remote: str | None = None,
    rclone_bin: str | None = None,
    run_fn: Callable[..., subprocess.CompletedProcess[str]] = subprocess.run,
    now_epoch: int | None = None,
) -> dict[str, Any]:
    start_ts = time.monotonic()
    sync_epoch = int(now_epoch if now_epoch is not None else time.time())
    sync_at = datetime.fromtimestamp(sync_epoch).strftime("%Y-%m-%d %H:%M")

    resolved_bin = rclone_bin or shutil.which("rclone")
    remote, is_configured, discovery_err = resolve_target_remote(
        configured_remote=configured_remote,
        rclone_bin=resolved_bin,
        run_fn=run_fn,
    )

    if not is_configured or not remote or not resolved_bin:
        return {
            "configured": bool(discovery_err and is_configured),
            "status": "failed" if (discovery_err and is_configured) else "unconfigured",
            "remote": remote,
            "last_sync_epoch": sync_epoch,
            "last_sync_at": sync_at,
            "duration_seconds": round(time.monotonic() - start_ts, 1),
            "retention_days": retention_days,
            "error_summary": discovery_err or "未配置可用 rclone 异地远端",
        }

    if not isinstance(retention_days, int) or isinstance(retention_days, bool) or retention_days < 1:
        return {
            "configured": True,
            "status": "failed",
            "remote": remote,
            "last_sync_epoch": sync_epoch,
            "last_sync_at": sync_at,
            "duration_seconds": round(time.monotonic() - start_ts, 1),
            "retention_days": retention_days,
            "error_summary": "OFFSITE_RETENTION_DAYS 必须为大于等于 1 的整数",
        }

    clean_dest = validate_dest_subpath(dest_subpath)
    if not clean_dest:
        return {
            "configured": True,
            "status": "failed",
            "remote": remote,
            "last_sync_epoch": sync_epoch,
            "last_sync_at": sync_at,
            "duration_seconds": round(time.monotonic() - start_ts, 1),
            "retention_days": retention_days,
            "error_summary": "非法 RCLONE_OFFSITE_DEST 路径（禁止为空、根目录或包含 ..）",
        }

    target_uri = f"{remote}:{clean_dest}"
    copy_cmd = [
        resolved_bin,
        "copy",
        backup_dir,
        target_uri,
        "--include",
        "*.sql.gz",
        "--include",
        "*.db.gz",
        "--include",
        "*.tar.gz",
        "--transfers",
        "4",
        "--timeout",
        "30s",
        "--contimeout",
        "15s",
    ]
    try:
        copy_proc = run_fn(copy_cmd, capture_output=True, text=True, timeout=1200, check=False)
    except subprocess.TimeoutExpired:
        return {
            "configured": True,
            "status": "failed",
            "remote": remote,
            "last_sync_epoch": sync_epoch,
            "last_sync_at": sync_at,
            "duration_seconds": round(time.monotonic() - start_ts, 1),
            "retention_days": retention_days,
            "error_summary": "rclone 异地同步超时 (1200s)",
        }
    except Exception as exc:
        return {
            "configured": True,
            "status": "failed",
            "remote": remote,
            "last_sync_epoch": sync_epoch,
            "last_sync_at": sync_at,
            "duration_seconds": round(time.monotonic() - start_ts, 1),
            "retention_days": retention_days,
            "error_summary": sanitize_error_summary(str(exc)),
        }

    if copy_proc.returncode != 0:
        raw_err = f"{copy_proc.stderr}\n{copy_proc.stdout}"
        lower_err = raw_err.lower()
        status = "auth_expired" if ("invalid_grant" in lower_err or "couldn't fetch token" in lower_err) else "failed"
        summary = (
            f"rclone 远端 {remote} OAuth 授权已过期，需重新授权"
            if status == "auth_expired"
            else sanitize_error_summary(raw_err)
        )
        return {
            "configured": True,
            "status": status,
            "remote": remote,
            "last_sync_epoch": sync_epoch,
            "last_sync_at": sync_at,
            "duration_seconds": round(time.monotonic() - start_ts, 1),
            "retention_days": retention_days,
            "error_summary": summary,
        }

    # Prune backups older than retention_days on remote only after copy succeeds
    prune_cmd = [
        resolved_bin,
        "delete",
        target_uri,
        "--min-age",
        f"{retention_days}d",
        "--include",
        "*.sql.gz",
        "--include",
        "*.db.gz",
        "--include",
        "*.tar.gz",
    ]
    prune_warning: str | None = None
    try:
        prune_proc = run_fn(prune_cmd, capture_output=True, text=True, timeout=60, check=False)
        if getattr(prune_proc, "returncode", 0) != 0:
            prune_warning = sanitize_error_summary(f"远端旧备份清理失败: {prune_proc.stderr or prune_proc.stdout}")
    except Exception as exc:
        prune_warning = sanitize_error_summary(f"远端旧备份清理异常: {exc}")

    return {
        "configured": True,
        "status": "ok",
        "remote": remote,
        "last_sync_epoch": sync_epoch,
        "last_sync_at": sync_at,
        "duration_seconds": round(time.monotonic() - start_ts, 1),
        "retention_days": retention_days,
        "error_summary": prune_warning,
    }


def main() -> int:
    parser = argparse.ArgumentParser(description="Sync local hot backups to offsite rclone remote")
    parser.add_argument("--backup-dir", default=DEFAULT_BACKUP_DIR, help="Local database backup dir")
    parser.add_argument("--status-output", default=DEFAULT_STATUS_OUTPUT, help="Offsite sync status JSON path")
    parser.add_argument("--config", default=DEFAULT_CONFIG_PATH, help="Optional config file path")
    parser.add_argument("--fail-soft", action="store_true", help="Exit 0 even if offsite sync fails")
    args = parser.parse_args()

    cfg = load_offsite_config(args.config)
    raw_ret = str(cfg.get("OFFSITE_RETENTION_DAYS", DEFAULT_RETENTION_DAYS)).strip()
    try:
        retention = int(raw_ret)
    except ValueError:
        retention = 0
    result = sync_offsite_backups(
        backup_dir=args.backup_dir,
        dest_subpath=cfg.get("RCLONE_OFFSITE_DEST", DEFAULT_DEST_PATH),
        retention_days=retention,
        configured_remote=cfg.get("RCLONE_OFFSITE_REMOTE"),
    )
    write_json_atomic(args.status_output, result)
    print(f"[offsite_backup] status={result['status']} remote={result.get('remote')}")
    if args.fail_soft or result["status"] == "ok":
        return 0
    return 1


if __name__ == "__main__":
    raise SystemExit(main())
