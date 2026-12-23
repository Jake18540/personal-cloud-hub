#!/usr/bin/env python3
"""租户注销备份保留期清理脚本（默认保留 5 天后永久清理）。

用法：
  python3 cleanup_tenant_backups.py --dry-run
  python3 cleanup_tenant_backups.py --retention-days 5
"""
from __future__ import annotations

import argparse
import json
import time
from pathlib import Path

DEFAULT_BACKUP_DIR = Path("/data/backups/tenants")


def prune_expired_tenant_backups(
    backup_dir: Path = DEFAULT_BACKUP_DIR,
    retention_days: int = 5,
    now_ts: float | None = None,
    dry_run: bool = False,
) -> dict:
    if retention_days < 1:
        raise ValueError("retention_days must be >= 1")
    now = now_ts if now_ts is not None else time.time()
    cutoff = now - retention_days * 86400
    if not backup_dir.exists():
        return {"ok": True, "deleted": [], "kept": []}
    deleted: list[str] = []
    kept: list[str] = []
    for p in sorted(backup_dir.glob("vanblog-*.tar.gz")):
        if not p.is_file():
            continue
        if p.stat().st_mtime < cutoff:
            if not dry_run:
                p.unlink()
            deleted.append(p.name)
        else:
            kept.append(p.name)
    return {"ok": True, "retentionDays": retention_days, "dryRun": dry_run, "deleted": deleted, "kept": kept}


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--dir", default=str(DEFAULT_BACKUP_DIR))
    ap.add_argument("--retention-days", type=int, default=5)
    ap.add_argument("--dry-run", action="store_true")
    args = ap.parse_args()
    res = prune_expired_tenant_backups(Path(args.dir), args.retention_days, dry_run=args.dry_run)
    print(json.dumps(res, ensure_ascii=False))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
