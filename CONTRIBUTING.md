# Contributing to LiuKoushuiHub / 贡献指南

Thank you for your interest in contributing! This project welcomes bug reports, feature proposals, documentation improvements, and pull requests.

感谢你对本项目的关注与贡献！欢迎提交 Bug 反馈、功能建议、文档改进与 Pull Request。

---

## Development Setup / 开发环境

### Requirements / 环境要求
- **Android Client (`LiukoushuiHub/`)**: JDK 17+, Android SDK 35 (minSdk 26), Gradle wrapper (included)
- **Account Server (`hub-accounts/`) & Ops Scripts (`scripts/`)**: Python 3.11+ (standard library only, zero third-party runtime dependencies)
- **Edge APIs (`feedback-api/`, `notice-admin/`)**: OpenResty / LuaJIT (optional for local Lua unit tests)

### Local Secrets & Signing (Never Commit) / 本地配置（切勿入库）
1. Copy `LiukoushuiHub/hub-secrets.properties.example` to `LiukoushuiHub/hub-secrets.properties` (gitignored).
   - Leave values blank for standard open-source builds; the app compiles cleanly with empty defaults.
2. For release builds, configure signing via environment variables (`KEYSTORE_FILE`, `KEYSTORE_PASSWORD`, `KEYSTORE_ALIAS`, `KEYSTORE_KEY_PASSWORD`) or `keystore.properties` (gitignored).
3. For `hub-accounts/`, copy `hub-accounts/.env.example` to `/etc/hub-accounts/hub-accounts.env` (`chmod 600`).

---

## Running Checks Before Submitting a PR / 提交 PR 前必跑校验

```bash
# 1. Account server unit tests
python3 -m unittest discover -s hub-accounts/tests

# 2. Backup & ops script unit tests
python3 -m unittest discover -s scripts/tests

# 3. Room database migration gate & mutation self-tests
python3 LiukoushuiHub/scripts/verify_migrations.py
python3 LiukoushuiHub/scripts/selftest_verify_migrations.py

# 4. Feedback Lua API unit tests (requires luajit)
luajit feedback-api/tests/test_parse.lua

# 5. Android unit tests
cd LiukoushuiHub && ./gradlew testDebugUnitTest --no-daemon
```

---

## Pull Request Guidelines / PR 规范

1. Fork the repository and create a topic branch from `main` (e.g. `feat/short-name` or `fix/issue-desc`).
2. Keep changes focused and minimal; avoid mixing unrelated refactors with bug fixes.
3. Add or update unit tests for behavioral changes (especially database migrations, auth/security logic, backup scripts, and multi-account isolation).
4. **Never commit secrets, real domains, private IPs, API keys, tokens, keystores, or personal data.** Run a credential scan before opening a PR.
5. Follow [Conventional Commits](https://www.conventionalcommits.org/) (e.g. `feat:`, `fix:`, `docs:`, `test:`, `chore:`).
6. If modifying Room entities or schema:
   - Export the updated schema JSON under `LiukoushuiHub/app/schemas/`.
   - Add an explicit `Migration(x, y)` (avoid `fallbackToDestructiveMigration`).
   - Verify both `verify_migrations.py` and `selftest_verify_migrations.py` pass.

## Exporting a Sanitized Open-Source Snapshot / 导出脱敏开源快照

If maintaining a public fork alongside a private self-hosted deployment, use:

```bash
python3 scripts/export_oss_repo.py --target /path/to/oss-export
```

The script strips private operational archives, replaces personal deployment identifiers with placeholders, runs a fail-closed secret/PII scan, and creates a clean orphan snapshot without private git history.

## License / 许可协议

By contributing to this repository, you agree that your contributions will be licensed under the [MIT License](./LICENSE).
