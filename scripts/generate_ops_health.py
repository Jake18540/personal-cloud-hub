#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Generate read-only summary metrics into /opt/1panel/apps/openresty/openresty/root/app/ops_health.json."""

from __future__ import annotations

import argparse
from datetime import datetime
import json
import math
import os
import re
import socket
import time
from typing import Any, Callable, Iterable

DEFAULT_OUTPUT_PATH = "/opt/1panel/apps/openresty/openresty/root/app/ops_health.json"
DEFAULT_BACKUP_DIR = "/data/backups/database"
DEFAULT_DISK_HISTORY_PATH = "/var/lib/liukoushui/disk_history.json"
DEFAULT_OFFSITE_STATUS_PATH = "/var/lib/liukoushui/offsite_backup.json"
DEFAULT_VERIFY_STATUS_PATH = "/var/lib/liukoushui/backup_verify.json"
DEFAULT_VANBLOG_TENANTS_DIR = "/data/apps"
MIN_VALID_BACKUP_BYTES = 1024
VERIFY_STALE_DAYS = 8.0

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

DISK_MOUNTS: tuple[tuple[str, str], ...] = (
    ("/", "系统盘 /"),
    ("/data", "数据盘 /data"),
)


def format_uptime_zh(uptime_seconds: float) -> str:
    total_minutes = max(0, int(uptime_seconds // 60))
    days, rem_minutes = divmod(total_minutes, 24 * 60)
    hours, minutes = divmod(rem_minutes, 60)
    if days > 0:
        return f"{days}天 {hours}小时"
    if hours > 0:
        return f"{hours}小时 {minutes}分"
    return f"{minutes}分钟"


def read_uptime_seconds(proc_uptime_path: str = "/proc/uptime") -> float:
    try:
        with open(proc_uptime_path, "r", encoding="utf-8") as fh:
            first_token = fh.read().strip().split()[0]
            return max(0.0, float(first_token))
    except Exception:
        return 0.0


def read_memory_usage(proc_meminfo_path: str = "/proc/meminfo") -> dict[str, Any] | None:
    try:
        total_kb = None
        avail_kb = None
        with open(proc_meminfo_path, "r", encoding="utf-8") as fh:
            for line in fh:
                if line.startswith("MemTotal:"):
                    total_kb = int(line.split()[1])
                elif line.startswith("MemAvailable:"):
                    avail_kb = int(line.split()[1])
        if not total_kb or total_kb <= 0 or avail_kb is None:
            return None
        used_kb = max(0, total_kb - avail_kb)
        total_mb = round(total_kb / 1024)
        used_mb = round(used_kb / 1024)
        usage_pct = round((used_kb / total_kb) * 100.0, 1)
        return {
            "used_mb": used_mb,
            "total_mb": total_mb,
            "usage_pct": usage_pct,
        }
    except Exception:
        return None


def collect_disk_metrics(
    mounts: Iterable[tuple[str, str]] = DISK_MOUNTS,
    statvfs_fn: Callable[[str], os.statvfs_result] = os.statvfs,
    exists_fn: Callable[[str], bool] = os.path.exists,
) -> list[dict[str, Any]]:
    disks: list[dict[str, Any]] = []
    seen_fs: set[tuple[int, int, int]] = set()
    for mount_path, label in mounts:
        if not exists_fn(mount_path):
            continue
        try:
            st = statvfs_fn(mount_path)
        except OSError:
            continue
        if st.f_blocks <= 0:
            continue
        # Skip duplicate bind/same filesystem if total/blocks/fsid identical after root
        fs_sig = (int(st.f_blocks), int(st.f_bsize), int(st.f_files))
        if mount_path != "/" and fs_sig in seen_fs and not os.path.ismount(mount_path):
            continue
        seen_fs.add(fs_sig)

        total_bytes = st.f_blocks * st.f_frsize
        free_bytes = st.f_bavail * st.f_frsize
        used_bytes = max(0, total_bytes - (st.f_bfree * st.f_frsize))
        gb = 1024 ** 3
        total_gb = round(total_bytes / gb, 1)
        used_gb = round(used_bytes / gb, 1)
        free_gb = round(free_bytes / gb, 1)
        # Match `df` convention: used / (used + available) when available
        denom = used_bytes + free_bytes
        usage_pct = round((used_bytes / denom) * 100.0, 1) if denom > 0 else 0.0
        disks.append(
            {
                "mount": mount_path,
                "label": label,
                "used_gb": used_gb,
                "total_gb": total_gb,
                "free_gb": free_gb,
                "usage_pct": usage_pct,
            }
        )
    return disks


def collect_daily_backups(
    backup_dir: str = DEFAULT_BACKUP_DIR,
    target_date: datetime | None = None,
    expected_backups: tuple[tuple[str, str], ...] | None = None,
    min_size_bytes: int = MIN_VALID_BACKUP_BYTES,
    tenants_dir: str | None = None,
) -> dict[str, Any]:
    now_dt = target_date or datetime.now()
    date_compact = now_dt.strftime("%Y%m%d")
    date_iso = now_dt.strftime("%Y-%m-%d")
    tenant_entries = discover_tenant_backups(tenants_dir) if tenants_dir is not None else ()
    effective_expected = (
        expected_backups
        if expected_backups is not None
        else (EXPECTED_BACKUPS + tenant_entries)
    )

    candidates_by_prefix: dict[str, list[tuple[int, int, int, str]]] = {}
    prefix_pattern = re.compile(r"^([A-Za-z0-9._-]+?)_(backup|keys)_(\d{8})_")

    if os.path.isdir(backup_dir):
        try:
            with os.scandir(backup_dir) as entries:
                for entry in entries:
                    if not entry.is_file(follow_symlinks=False):
                        continue
                    match = prefix_pattern.match(entry.name)
                    if not match:
                        continue
                    prefix, kind, file_date = match.groups()
                    if file_date != date_compact:
                        continue
                    stat = entry.stat(follow_symlinks=False)
                    if stat.st_size < min_size_bytes:
                        continue
                    # Prefer `_backup_` over auxiliary `_keys_` archives, then newest mtime
                    kind_rank = 1 if kind == "backup" else 0
                    candidates_by_prefix.setdefault(prefix, []).append(
                        (kind_rank, int(stat.st_mtime), int(stat.st_size), entry.name)
                    )
        except OSError:
            pass

    items: list[dict[str, Any]] = []
    tenant_items: list[dict[str, Any]] = []
    ready_count = 0
    for prefix, label in effective_expected:
        matches = candidates_by_prefix.get(prefix, [])
        if matches:
            matches.sort(reverse=True)
            _, mtime_epoch, size_bytes, file_name = matches[0]
            ready_count += 1
            entry = {
                "name": prefix,
                "label": label,
                "present": True,
                "file_name": file_name,
                "size_bytes": size_bytes,
                "modified_epoch": mtime_epoch,
            }
        else:
            entry = {
                "name": prefix,
                "label": label,
                "present": False,
                "file_name": None,
                "size_bytes": 0,
                "modified_epoch": 0,
            }
        items.append(entry)
        if prefix.startswith("vanblog_tenant_"):
            tenant_items.append(entry)

    return {
        "date": date_iso,
        "ready_count": ready_count,
        "total_count": len(effective_expected),
        "items": items,
        "tenant_backups": tenant_items,
    }


def load_optional_json_status(path: str | None) -> dict[str, Any] | None:
    if not path or not os.path.isfile(path):
        return None
    try:
        with open(path, "r", encoding="utf-8") as fh:
            data = json.load(fh)
        return data if isinstance(data, dict) else None
    except Exception:
        return None


def _compute_window_delta(entries: list[dict[str, Any]], window_days: int) -> float | None:
    if len(entries) < 2:
        return None
    latest = entries[-1]
    latest_dt = datetime.strptime(latest["date"], "%Y-%m-%d")
    window_entries = [
        item for item in entries
        if 0 <= (latest_dt - datetime.strptime(item["date"], "%Y-%m-%d")).days <= window_days
    ]
    if len(window_entries) < 2:
        return None
    earliest = window_entries[0]
    span_days = (latest_dt - datetime.strptime(earliest["date"], "%Y-%m-%d")).days
    if span_days < 1:
        return None
    return round((float(latest["used_gb"]) - float(earliest["used_gb"])) / span_days, 3)


def update_and_compute_disk_trend(
    disks: list[dict[str, Any]],
    history_path: str | None = DEFAULT_DISK_HISTORY_PATH,
    target_date: datetime | None = None,
    max_history_days: int = 60,
) -> dict[str, Any] | None:
    target_disk = next((d for d in disks if d.get("mount") == "/data"), disks[0] if disks else None)
    if not target_disk:
        return None

    now_dt = target_date or datetime.now()
    today_iso = now_dt.strftime("%Y-%m-%d")
    target_mount = str(target_disk.get("mount", "/data"))
    used_gb = float(target_disk.get("used_gb", 0.0))
    total_gb = float(target_disk.get("total_gb", 0.0))
    usage_pct = float(target_disk.get("usage_pct", 0.0))

    raw_history: list[dict[str, Any]] = []
    if history_path and os.path.isfile(history_path):
        try:
            with open(history_path, "r", encoding="utf-8") as fh:
                loaded = json.load(fh)
            if isinstance(loaded, list):
                raw_history = loaded
        except Exception:
            raw_history = []

    by_date: dict[str, dict[str, Any]] = {}
    for row in raw_history:
        if not isinstance(row, dict):
            continue
        row_date = str(row.get("date", "")).strip()
        row_mount = str(row.get("mount", target_mount))
        if row_mount != target_mount or not re.match(r"^\d{4}-\d{2}-\d{2}$", row_date):
            continue
        try:
            by_date[row_date] = {
                "date": row_date,
                "mount": row_mount,
                "used_gb": round(float(row["used_gb"]), 2),
                "total_gb": round(float(row.get("total_gb", total_gb)), 2),
            }
        except (KeyError, TypeError, ValueError):
            continue

    by_date[today_iso] = {
        "date": today_iso,
        "mount": target_mount,
        "used_gb": round(used_gb, 2),
        "total_gb": round(total_gb, 2),
    }
    ordered = sorted(by_date.values(), key=lambda item: item["date"])[-max_history_days:]

    if history_path:
        try:
            parent_dir = os.path.dirname(os.path.abspath(history_path))
            os.makedirs(parent_dir, exist_ok=True)
            tmp_path = f"{history_path}.tmp.{os.getpid()}"
            with open(tmp_path, "w", encoding="utf-8") as fh:
                json.dump(ordered, fh, ensure_ascii=False, indent=2)
                fh.write("\n")
            os.chmod(tmp_path, 0o644)
            os.replace(tmp_path, history_path)
        except OSError:
            pass

    delta_7d = _compute_window_delta(ordered, 7)
    delta_30d = _compute_window_delta(ordered, 30)
    span_days = 0
    if len(ordered) >= 2:
        span_days = (
            datetime.strptime(ordered[-1]["date"], "%Y-%m-%d")
            - datetime.strptime(ordered[0]["date"], "%Y-%m-%d")
        ).days
    active_rate = delta_30d if (span_days >= 7 and delta_30d is not None) else delta_7d

    threshold_85_gb = total_gb * 0.85
    if total_gb > 0 and used_gb >= threshold_85_gb:
        estimated_days: int | None = 0
    elif total_gb > 0 and active_rate is not None and active_rate > 0.01:
        estimated_days = int(math.ceil((threshold_85_gb - used_gb) / active_rate))
    else:
        estimated_days = None

    return {
        "mount": target_mount,
        "used_gb": round(used_gb, 2),
        "total_gb": round(total_gb, 2),
        "usage_pct": round(usage_pct, 1),
        "sample_days": len(ordered),
        "avg_daily_delta_gb_7d": delta_7d,
        "avg_daily_delta_gb_30d": delta_30d,
        "estimated_days_to_85pct": estimated_days,
    }


def build_ops_health_payload(
    backup_dir: str = DEFAULT_BACKUP_DIR,
    now_epoch: int | None = None,
    target_date: datetime | None = None,
    history_path: str | None = DEFAULT_DISK_HISTORY_PATH,
    offsite_status_path: str | None = DEFAULT_OFFSITE_STATUS_PATH,
    verify_status_path: str | None = DEFAULT_VERIFY_STATUS_PATH,
    tenants_dir: str | None = None,
) -> dict[str, Any]:
    timestamp = int(now_epoch if now_epoch is not None else time.time())
    load_avg = [round(v, 2) for v in os.getloadavg()]
    memory = read_memory_usage()
    disks = collect_disk_metrics()
    root_disk = next((d for d in disks if d["mount"] == "/"), disks[0] if disks else None)

    legacy_disk = (
        {
            "used_gb": root_disk["used_gb"],
            "total_gb": root_disk["total_gb"],
            "usage_pct": root_disk["usage_pct"],
        }
        if root_disk
        else None
    )

    disk_trend = update_and_compute_disk_trend(
        disks=disks,
        history_path=history_path,
        target_date=target_date,
    )
    offsite_backup = load_optional_json_status(offsite_status_path) or {
        "configured": False,
        "status": "unconfigured",
        "remote": None,
        "last_sync_epoch": 0,
        "last_sync_at": "",
        "retention_days": 30,
        "error_summary": None,
    }
    backup_verify = load_optional_json_status(verify_status_path)
    if isinstance(backup_verify, dict):
        checked_epoch = backup_verify.get("checked_epoch")
        if isinstance(checked_epoch, (int, float)) and checked_epoch > 0:
            age_days: float | None = max(0.0, round((timestamp - checked_epoch) / 86400.0, 2))
        else:
            age_days = None
        backup_verify = {
            **backup_verify,
            "age_days": age_days,
            "stale": (age_days is None) or (age_days > VERIFY_STALE_DAYS),
        }

    return {
        "code": 200,
        "timestamp": timestamp,
        "telemetry_timestamp": timestamp,
        "vps": {
            "hostname": socket.gethostname(),
            "uptime": format_uptime_zh(read_uptime_seconds()),
            "load_average": load_avg,
            "memory": memory,
            "disk": legacy_disk,
            "disks": disks,
        },
        "backups": collect_daily_backups(
            backup_dir=backup_dir,
            target_date=target_date,
            tenants_dir=tenants_dir,
        ),
        "disk_trend": disk_trend,
        "offsite_backup": offsite_backup,
        "backup_verify": backup_verify,
    }


def write_ops_health_atomic(output_path: str, payload: dict[str, Any]) -> None:
    parent_dir = os.path.dirname(os.path.abspath(output_path))
    os.makedirs(parent_dir, exist_ok=True)
    tmp_path = f"{output_path}.tmp.{os.getpid()}"
    with open(tmp_path, "w", encoding="utf-8") as fh:
        json.dump(payload, fh, ensure_ascii=False, indent=2)
        fh.write("\n")
    os.chmod(tmp_path, 0o644)
    os.replace(tmp_path, output_path)


def main() -> int:
    parser = argparse.ArgumentParser(description="Generate read-only ops_health.json summary")
    parser.add_argument("--output", default=DEFAULT_OUTPUT_PATH, help="Target ops_health.json path")
    parser.add_argument("--backup-dir", default=DEFAULT_BACKUP_DIR, help="Database backup directory")
    parser.add_argument("--history-path", default=DEFAULT_DISK_HISTORY_PATH, help="Disk usage daily history path")
    parser.add_argument("--offsite-status", default=DEFAULT_OFFSITE_STATUS_PATH, help="Offsite sync status JSON path")
    parser.add_argument("--verify-status", default=DEFAULT_VERIFY_STATUS_PATH, help="Backup verify status JSON path")
    parser.add_argument("--tenants-dir", default=os.environ.get("VANBLOG_TENANTS_DIR", DEFAULT_VANBLOG_TENANTS_DIR), help="Tenant VanBlog parent directory")
    args = parser.parse_args()

    payload = build_ops_health_payload(
        backup_dir=args.backup_dir,
        history_path=args.history_path,
        offsite_status_path=args.offsite_status,
        verify_status_path=args.verify_status,
        tenants_dir=args.tenants_dir,
    )
    write_ops_health_atomic(args.output, payload)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
