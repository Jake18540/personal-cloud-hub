# `hub-accounts` — Multi-Account & Provisioning Server

Zero-dependency Python 3.11+ (stdlib only) authentication, account approval, and isolated tenant provisioning server.

## Security Design

- **Password hashing**: PBKDF2-HMAC-SHA256 (120,000 iterations, random salt, constant-time comparison).
- **Credential encryption**: `HUB_ACCOUNTS_MASTER_KEY` (32-byte Base64) encrypts internal `serviceCredentials` with HMAC-SHA256 keystream + authentication tag.
- **Session tokens**: HMAC-signed tokens carrying `sessionEpoch`; password changes/resets revoke all prior sessions immediately.
- **Delegated revocable Todo tokens**: Non-admin accounts accessing the shared main Todo DB receive per-account `hubmt_<user>_<hex>` tokens, exchanged strictly on loopback via OpenResty internal subrequest (`GET /api/hub-accounts/internal/todo-token-exchange`). Revoking access immediately returns `401`.
- **Admin access control**: Fail-closed `HUB_ACCOUNTS_ADMIN_TOKEN`; optional mobile approval routes (`applications`, `review`, `accounts`, `account/delete`, `provision/job`) accept the primary admin session (`HUB_ACCOUNTS_ADMIN_USER`) with rate limiting.
- **Abuse protection**: Sliding-window IP rate limiter (30 req/min), login lockout (5 failures / 300s), password policy enforcement (8–128 chars), and bounded audit log (`MAX_AUDIT_ENTRIES = 2000`).

## Key Endpoints

| Method | Path | Auth | Purpose |
| --- | --- | --- | --- |
| `GET` | `/api/hub-accounts/health` | Public | Liveness check |
| `POST` | `/api/hub-accounts/login` | `X-Hub-Signature` | Account login (returns session + `brandConfig` + `features`) |
| `POST` | `/api/hub-accounts/apply` | `X-Hub-Signature` | Submit account application (verified email required) |
| `POST` | `/api/hub-accounts/password/reset` | `X-Hub-Signature` | Reset password via email code (8–128 chars enforced) |
| `POST` | `/api/hub-accounts/todo/login` | Session + signature | Issue private or delegated main Todo token |
| `GET` | `/api/hub-accounts/internal/todo-token-exchange` | Loopback only | OpenResty subrequest exchange for `hubmt_*` tokens |
| `GET/POST` | `/api/hub-accounts/admin/*` | Admin token (or mobile allowlist) | Applications, review, accounts, delete, todo-access, brand, provision jobs |

## Configuration & Run

Copy [`.env.example`](./.env.example) to `/etc/hub-accounts/hub-accounts.env` (`chmod 600`) and populate the required keys. Full reference: [`../docs/SELF_HOSTING.md`](../docs/SELF_HOSTING.md).

```bash
python3 hub-accounts/server.py --host 127.0.0.1 --port 8787 --data-file /data/hub-accounts/accounts.json
python3 -m unittest discover -s hub-accounts/tests -v
```
