# Security Policy / 安全策略

## Supported Versions / 支持版本

| Version | Supported |
| --- | --- |
| Latest release (`v1.6.x`) | ✅ Yes |
| Older releases (`< v1.6.0`) | ❌ No (credentials rotated; clients `versionCode <= 125` rejected with HTTP 426) |

## Reporting a Vulnerability / 漏洞报告方式

Please **do not** open a public GitHub issue for suspected security vulnerabilities, authentication bypasses, or leaked credentials.

请**不要**在公开 Issue 中披露疑似安全漏洞、鉴权绕过或凭据泄露信息。

Instead, report vulnerabilities privately via:
- **GitHub Private Vulnerability Reporting**: [Report a vulnerability](https://github.com/your-org/personal-cloud-hub/security/advisories/new) under the repository's **Security** tab, or
- Email the maintainer directly with a concise description, reproduction steps, and impact assessment.

You can expect an initial acknowledgment within **72 hours** and a remediation timeline once reproduced.

## Security Architecture Highlights / 安全架构要点

- **Encrypted Local Credential Vault**: Android client stores service tokens and session credentials in `HubAccountVault` (PBKDF2 + AES-256-GCM + Android Keystore + optional Biometric unlock). Plaintext DataStore/SharedPreferences token storage is prohibited.
- **No Hardcoded Secrets in Source**: Build-time secrets (`HUB_ACCOUNTS_SIGNING_SECRET`, optional `DEFAULT_AI_API_KEY`) are injected from gitignored `hub-secrets.properties` or environment variables via `BuildConfig`.
- **Server-Side Account Isolation**:
  - Passwords hashed with PBKDF2-HMAC-SHA256 (120,000 iterations, random salt, constant-time comparison).
  - Delegated revocable tokens (`hubmt_*`) for shared Todo access, exchanged strictly on loopback via OpenResty internal subrequest.
  - Admin endpoints enforce fail-closed `admin_token` checks, Tailscale network restriction for non-mobile routes, and sliding-window rate limits.
- **Automated Security Gates**:
  - CI credential scanning (`.github/workflows/security-gate.yml`).
  - Pre-release full APK artifact scanning (`LiukoushuiHub/scripts/verify_apk_security.py`).
  - Room migration integrity & 17-case mutation self-tests (`LiukoushuiHub/scripts/verify_migrations.py`).
- **Release Hardening**: `HttpLoggingInterceptor` is restricted to `BuildConfig.DEBUG` (`NONE` in release); debug builds never reuse release signing keys.
