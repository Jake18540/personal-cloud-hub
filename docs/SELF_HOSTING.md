# Self-Hosting & Fine-Grained Configuration Guide

This guide walks through configuring every component of **personal-cloud-hub** on your own server and building the Android client.

---

## 1. Service Topology

| Component | Internal Bind | Example Domain | Data / Config Path |
| --- | --- | --- | --- |
| OpenResty Edge | `0.0.0.0:80,443` (`hub-openresty`) | `https://example.com` | `/data/hub/openresty/` |
| MariaDB 11.8 | `127.0.0.1:3306` (`hub-mariadb`) | internal only | `/data/hub/mariadb/data/` (`vikunja` DB) |
| VanBlog (Main) | `127.0.0.1:3000` (`vanblog`) | `https://example.com` | `/data/hub/apps/vanblog/data/vanblog.db` |
| VanBlog (Tenants) | `127.0.0.1:3101+` (`vanblog-<tenant>`) | `https://<tenant>.example.com` | `/data/hub/apps/vanblog-<tenant>/data/vanblog.db` |
| Vikunja (Todos) | `127.0.0.1:3456` (`vikunja.service`) | `https://todo.example.com` | `/data/hub/vikunja/` + MariaDB `vikunja` |
| Memos (Journal) | `127.0.0.1:5230` (`memos`, **pinned `0.31.0`**) | `https://memos.example.com` | `/data/hub/memos/memos_prod.db` |
| `hub-accounts` | `127.0.0.1:8787` (`hub-accounts.service`) | `https://accounts.example.com` | `/data/hub/hub-accounts/hub-accounts.env` |
| Magpie AI Gateway | `127.0.0.1:3425,3430` (`magpie`) | `https://magpie.example.com` | `/data/hub/magpie/config/` |
| Uptime Kuma | `127.0.0.1:3001` (`uptime-kuma`) | `https://kuma.example.com` | `/data/hub/kuma/kuma.db` |
| Vaultwarden | `127.0.0.1:8220` (`vaultwarden`) | `https://vault.example.com` | `/data/hub/vaultwarden/` |

> **Important version lock:** Pin Memos to **`neosmemo/memos:0.31.0`** — do **not** track `:stable` (26.x breaks `feedback-api` with HTTP 410). Legacy `halo-pro` (Halo 2) and `ai-gateway` are decommissioned; AI traffic is unified on `magpie`.

Keep all upstream services bound to `127.0.0.1` or internal Docker networks; expose only ports `80` and `443` through `hub-openresty`. No 1Panel panel is required — the stack runs under plain Docker Compose (`/data/hub/docker-compose.yml`).

---

## 2. `hub-accounts` Server Configuration

Copy [`hub-accounts/.env.example`](../hub-accounts/.env.example) to `/etc/hub-accounts/hub-accounts.env` (`chmod 600`).

### Required Secrets (refuses to start if empty)
- `HUB_ACCOUNTS_MASTER_KEY`: `python3 -c "import base64,os;print(base64.b64encode(os.urandom(32)).decode())"`
- `HUB_ACCOUNTS_ADMIN_TOKEN`: `openssl rand -hex 32`
- `HUB_ACCOUNTS_SIGNING_SECRET`: `openssl rand -hex 24` (must match Android `hub-secrets.properties`)

### Key Optional Settings
- `HUB_ACCOUNTS_ADMIN_USER`: Primary admin account name (set to your preferred username; defaults to legacy `LiuKoushui`).
- `RESEND_API_KEY` & `HUB_ACCOUNTS_MAIL_FROM`: Enable verification/welcome email delivery via Resend.
- `HUB_VANBLOG_APPS_DIR`, `HUB_VANBLOG_BASE_PORT`, `HUB_NGINX_TENANT_DIR`, `HUB_TENANT_BACKUPS_DIR`, `OPENRESTY_CONTAINER`: Multi-tenant VanBlog provisioning paths.
- `CLOUDFLARE_API_TOKEN`, `CLOUDFLARE_ZONE_ID`, `VPS_PUBLIC_IP`: Optional automated DNS A-record creation.

### systemd Unit Example (`/etc/systemd/system/hub-accounts.service`)

```ini
[Unit]
Description=hub-accounts server
After=network.target

[Service]
Type=simple
EnvironmentFile=/data/hub/hub-accounts/hub-accounts.env
ExecStart=/usr/bin/python3 /data/hub/hub-accounts/code/server.py --host 127.0.0.1 --port 8787 --data-file /data/hub/hub-accounts/data/accounts.json
Restart=always
RestartSec=3
NoNewPrivileges=true

[Install]
WantedBy=multi-user.target
```

---

## 3. OpenResty & Lua Edge Services

1. Deploy `nginx/00-global-limits.conf` first so shared zones load before site configs.
2. Replace `example.com` and TLS certificate paths in `nginx/*.conf`.
3. Keep `location ^~ /api/hub-accounts/internal/ { return 404; }` in `accounts.<domain>.conf` and keep `/_internal/hub-todo-exchange` marked `internal;` in `todo.<domain>.conf`.
4. Copy `notice-admin/secret.key.example` to `notice-admin/secret.key` (`chmod 600`) with a strong single-line token.
5. Validate before reloading:
   ```bash
   docker exec hub-openresty openresty -t
   docker exec hub-openresty openresty -s reload
   ```

---

## 4. Backups, Verification & Telemetry

1. Copy [`scripts/offsite_backup.conf.example`](../scripts/offsite_backup.conf.example) to `/etc/liukoushui/offsite_backup.conf` (`chmod 600`) after setting up an encrypted `rclone` remote.
2. Override any path in `scripts/daily_backup.sh` via env vars (`BACKUP_DIR`, `MARIADB_CONTAINER`, `MEMOS_DB`, `AIGATEWAY_DB`, `KUMA_DB`, `VANBLOG_DB`, `VANBLOG_TENANTS_DIR`, `MAGPIE_PARENT`, `VAULTWARDEN_DIR`, `SYNC_OFFSITE_SCRIPT`, `OFFSITE_FAIL_SOFT`, `MIN_BACKUP_BYTES`).
3. Recommended cron entries:
   ```cron
   30 3 * * * /usr/local/bin/daily_backup.sh >> /var/log/liukoushui/daily_backup.log 2>&1
   30 4 * * 0 /usr/bin/python3 /usr/local/bin/verify_backups.py >> /var/log/liukoushui/verify_backups.log 2>&1
   */2 * * * * /usr/bin/python3 /usr/local/bin/generate_ops_health.py > /dev/null 2>&1
   */5 * * * * /data/scripts/feedback_snapshot.sh > /dev/null 2>&1
   */15 * * * * /usr/bin/python3 /usr/local/bin/audit_api_ops.py > /dev/null 2>&1
   ```

---

## 5. Android Client Build & Customization

1. Copy [`LiukoushuiHub/hub-secrets.properties.example`](../LiukoushuiHub/hub-secrets.properties.example) to `LiukoushuiHub/hub-secrets.properties` (gitignored). Leave blank for default OSS builds.
2. Edit `LiukoushuiHub/app/src/main/java/online/liukoushuiblog/hub/core/common/AppConfig.kt` to point `DEFAULT_*_BASE_URL` to your own domain.
3. For release builds, provide `KEYSTORE_FILE`, `KEYSTORE_PASSWORD`, `KEYSTORE_ALIAS`, and `KEYSTORE_KEY_PASSWORD` via env vars or gitignored `LiukoushuiHub/keystore.properties`.
4. Run all checks:
   ```bash
   python3 -m unittest discover -s hub-accounts/tests
   python3 -m unittest discover -s scripts/tests
   python3 LiukoushuiHub/scripts/verify_migrations.py
   python3 LiukoushuiHub/scripts/selftest_verify_migrations.py
   luajit feedback-api/tests/test_parse.lua
   cd LiukoushuiHub && ./gradlew testDebugUnitTest --no-daemon
   ```

---

## 6. Recommended GitHub Repository Settings

- Enable **Private vulnerability reporting**, **Dependabot alerts**, and **Secret scanning** under *Settings → Code security*.
- Protect `main` with required status checks: `Security & Credential Gate`, `Room Migration & Schema Gate`, and `Tests`.
- Keep `.github/workflows/vps-watchdog.yml` manual (`workflow_dispatch`) unless you set `ENABLE_VPS_WATCHDOG=true` and configure your own secrets on a fork.
