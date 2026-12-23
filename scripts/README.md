# Backup, Telemetry & Ops Scripts

Self-hosted operations scripts for atomic backups, offsite sync, recoverability checks, telemetry generation, and API auditing.

## Core Operations Scripts

| Script | Purpose | Typical Schedule |
| --- | --- | --- |
| `daily_backup.sh` | Atomic daily hot backups (MariaDB + SQLite online backup + dynamic `vanblog-*/data/vanblog.db` tenant discovery), 14-day retention, and offsite sync | `30 3 * * *` |
| `sync_offsite_backup.py` | Encrypted offsite backup sync via `rclone` (reads `/etc/liukoushui/offsite_backup.conf`, see [`offsite_backup.conf.example`](./offsite_backup.conf.example)) | Invoked by `daily_backup.sh` |
| `verify_backups.py` | Non-destructive backup verification (`PRAGMA integrity_check` for SQLite, `Dump completed` check for MariaDB, dynamic tenant coverage) | `30 4 * * 0` |
| `generate_ops_health.py` | Produces read-only `ops_health.json` with load, memory, disk trends, core + `tenant_backups` status, SSL expiry, and verify freshness | `*/2 * * * *` |
| `audit_api_ops.py` | Periodic API audit log anomaly scan | `*/15 * * * *` |
| `feedback_snapshot.sh` | Generates cached public feedback JSON snapshot | `*/5 * * * *` |

## Deployment & Page Utilities

- `deploy_vanblog_pages.py` / `build_vanblog_pages_md.py`: Render & publish client download/portal pages into VanBlog.
- `deploy_notice.py`: Publish remote app announcements (`notice.json`).
- `generate_version_json.py`: Generate `version.json` with SHA-256 checksums and changelog history.
- Legacy Halo helpers (`deploy_app_page.py`, `deploy_portal_page.py`, `halo_deploy_utils.py`) are retained for historical reference.

## Tests

```bash
python3 -m unittest discover -s scripts/tests -v
```

Full environment variable reference and cron examples: [`../docs/SELF_HOSTING.md`](../docs/SELF_HOSTING.md).
