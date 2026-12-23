# LiuKoushuiHub

[![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg)](./LICENSE)
[![Android](https://img.shields.io/badge/Android-API%2026%2B%20%7C%20Kotlin%202.3.10-3DDC84.svg)](./LiukoushuiHub)
[![Python](https://img.shields.io/badge/Backend-Python%203.11%2B%20stdlib-3776AB.svg)](./hub-accounts)

An offline-first **self-hosted personal cloud hub** combining a native Android client (Jetpack Compose, Room, Hilt, Koog AI Agent, Glance widgets), a zero-dependency Python multi-account server, OpenResty/Lua edge APIs, and automated encrypted backup & release pipelines.

**开源自托管个人云端中枢**：集成了 Android 原生客户端（Jetpack Compose / Room / Hilt / Koog Agent / Glance 桌面微件）、纯标准库 Python 多账号服务、OpenResty + Lua 边缘网关与全链路备份/发布门禁。

---

## Features / 核心特性

- **Tasks & Offline Sync (Vikunja)**: Offline-first Room queue with idempotency keys, recurring task rollover, calendar views, natural-language quick add, Pomodoro focus timer, DND-bypassing urgent alarms, and account-scoped scheduling isolation.
- **Notes & Journal (Memos)**: Timeline & photo wall, memory walk, monthly heatmap, and AI-assisted weekly/monthly review drafts.
- **Blog Publishing (VanBlog)**: Paginated article reader, fullscreen image gallery, and embedded studio console.
- **AI Assistant (Koog Agent)**: Multi-turn tool-calling agent with 16 controlled tools across 3 risk tiers (`READ_SILENT`, `WRITE_OPTIMISTIC`, `WRITE_CONFIRM_CARD`), plus local hybrid RAG.
- **Multi-Account & Security**:
  - `HubAccountVault`: PBKDF2 + AES-256-GCM + Android Keystore + optional Biometric unlock.
  - Pure stdlib `hub-accounts` server with PBKDF2-HMAC-SHA256 (120k iterations), HMAC session tokens with epoch revocation, revocable delegated Todo tokens (`hubmt_*`), sliding-window rate limiting, and fail-closed admin auth.
- **Automated Backup & Telemetry**:
  - Atomic daily hot backups (MariaDB + SQLite online backup + dynamic multi-tenant VanBlog SQLite discovery).
  - Encrypted offsite sync via `rclone` (e.g. Cloudflare R2) with non-silent failure reporting.
  - Weekly non-destructive `PRAGMA integrity_check` verification and read-only `ops_health.json` dashboard telemetry.
- **Hardened Engineering Gates**:
  - Source & full APK artifact credential scanning.
  - Room migration verifier (`v4 -> v12`) with 17 mutation self-tests.
  - R8 release smoke verification.

## Architecture / 系统架构

```text
Android Client (Compose + Room v12 + Hilt + Koog Agent + Glance)
   │ HTTPS · Encrypted HubAccountVault · X-Hub-Signature HMAC
   ▼
OpenResty Edge Gateway (TLS 1.2/1.3 · HSTS · Rate Limit · Lua APIs)
   ├── /api/public/feedback   → feedback-api (Lua, idempotent, contact redacted on GET)
   ├── /notice-admin          → notice-admin (Lua, constant-time auth, atomic writes)
   ├── todo.<domain>          → Vikunja + loopback hubmt_* token exchange
   ├── memos.<domain>         → Memos
   ├── accounts.<domain>      → hub-accounts (Python stdlib, 127.0.0.1:8787)
   └── <tenant>.<domain>      → Isolated tenant VanBlog containers
   ▼
Ops Layer: daily_backup.sh → rclone offsite → verify_backups.py → ops_health.json
```

## Repository Structure / 目录结构

```text
.
├── LiukoushuiHub/      # Android native client (Kotlin 2.3.10, Compose, Room v12, Hilt, R8)
│   ├── app/schemas/    # Exported Room schemas (4.json ~ 12.json)
│   ├── scripts/        # Migration gate, 17-case mutation tests, APK security scanner
│   └── hub-secrets.properties.example
├── hub-accounts/       # Zero-dependency Python multi-account & provisioning server
│   └── .env.example
├── feedback-api/       # OpenResty Lua feedback gateway + LuaJIT unit tests
├── notice-admin/       # Remote notice admin UI & Lua API
├── nginx/              # OpenResty TLS/proxy/isolation configuration templates
├── scripts/            # Backup, verification, telemetry, release & OSS export scripts
└── .github/            # CI gates (security, migration, watchdog) & community templates
```

## Quick Start / 快速开始

### 1. Android Client

```bash
cd LiukoushuiHub
cp hub-secrets.properties.example hub-secrets.properties  # optional; leave blank for OSS builds
./gradlew testDebugUnitTest --no-daemon
./gradlew assembleDebug --no-daemon
```

Release signing reads `KEYSTORE_FILE`, `KEYSTORE_PASSWORD`, `KEYSTORE_ALIAS`, and `KEYSTORE_KEY_PASSWORD` (or gitignored `keystore.properties`). No passwords or API keys are hardcoded in source.

### 2. Multi-Account Server (`hub-accounts`)

```bash
cp hub-accounts/.env.example /etc/hub-accounts/hub-accounts.env
chmod 600 /etc/hub-accounts/hub-accounts.env
# Edit with generated strong secrets, then run:
python3 hub-accounts/server.py --host 127.0.0.1 --port 8787 --data-file /data/hub-accounts/accounts.json
```

### 3. Tests & Quality Gates

```bash
python3 -m unittest discover -s hub-accounts/tests
python3 -m unittest discover -s scripts/tests
python3 LiukoushuiHub/scripts/verify_migrations.py
python3 LiukoushuiHub/scripts/selftest_verify_migrations.py
luajit feedback-api/tests/test_parse.lua
```

## Exporting a Clean Open-Source Snapshot / 导出脱敏开源快照

If you maintain a private self-hosted deployment alongside a public fork, run:

```bash
python3 scripts/export_oss_repo.py --target /path/to/clean-oss-repo
```

This strips private operational archives, replaces personal deployment identifiers with `example.com` / placeholder values, runs a fail-closed secret & PII scan, and outputs a clean standalone directory without private git history.

## Contributing & Security / 贡献与安全

- Read [docs/SELF_HOSTING.md](./docs/SELF_HOSTING.md) for the complete self-hosting & configuration reference.
- Read [CONTRIBUTING.md](./CONTRIBUTING.md) before opening a pull request.
- Report security issues privately per [SECURITY.md](./SECURITY.md).
- Participation is governed by [CODE_OF_CONDUCT.md](./CODE_OF_CONDUCT.md).

## Acknowledgments & Related Open-Source Projects / 致谢与关联开源项目

This project integrates with and builds upon outstanding open-source software, including:

- **Self-Hosted Ecosystem (external, not bundled)**: [Vikunja](https://github.com/go-vikunja/vikunja) (`AGPL-3.0`), [VanBlog](https://github.com/Mereithhh/vanblog) (`GPL-3.0`), [Memos](https://github.com/usememos/memos) (`MIT`), [Vaultwarden](https://github.com/dani-garcia/vaultwarden) (`AGPL-3.0`), [Uptime Kuma](https://github.com/louislam/uptime-kuma) (`MIT`), [OpenResty](https://github.com/openresty/openresty) (`BSD-2-Clause`), and [rclone](https://github.com/rclone/rclone) (`MIT`).
- **Core Libraries & Tooling**: [Kotlin](https://github.com/JetBrains/kotlin), [Jetpack Compose / Room / Glance](https://github.com/androidx/androidx), [Dagger Hilt](https://github.com/google/dagger), [JetBrains Koog](https://github.com/JetBrains/koog), [Retrofit](https://github.com/square/retrofit), [OkHttp](https://github.com/square/okhttp), [Ktor](https://github.com/ktorio/ktor), [Coil](https://github.com/coil-kt/coil), [multiplatform-markdown-renderer](https://github.com/mikepenz/multiplatform-markdown-renderer), [LuaJIT](https://github.com/LuaJIT/LuaJIT), [lua-cjson](https://github.com/openresty/lua-cjson), and [lua-resty-http](https://github.com/ledgetech/lua-resty-http).

For the complete versioned dependency and license matrix, see [THIRD_PARTY_NOTICES.md](./THIRD_PARTY_NOTICES.md) and [NOTICE](./NOTICE).

## License / 开源协议

Released under the [MIT License](./LICENSE).
