# Nginx / OpenResty Reverse Proxy Templates

Hardened TLS 1.2/1.3, HSTS, rate-limiting, and service isolation templates for OpenResty (`conf.d/`). Replace `example.com` with your own domain before deploying.

## File Index

| Config File | Role | Notes |
| --- | --- | --- |
| `00-global-limits.conf` | HTTP-level global limits | Defines `feedback_write` (3r/m), `feedback_read` (60r/m), `feedback_cache` shared dict, and `$hub_connection_upgrade` map. Must load first (`00-` prefix). |
| `example.com.conf` | Main site (`VanBlog`) | Blog reverse proxy, HSTS, `/api/public/feedback` Lua gateway, `/notice-admin` API, and static app distribution. |
| `todo.example.com.conf` | Vikunja API | Exposes `/api/` only (web UI disabled) with internal loopback subrequest exchange for revocable `hubmt_*` delegated tokens. |
| `memos.example.com.conf` | Memos | Notes/journal reverse proxy with TLS and security headers. |
| `accounts.example.com.conf` / `hub-accounts.example.com.conf` | `hub-accounts` | Public endpoints + 5 mobile admin routes; blocks `/api/hub-accounts/internal/` (`404`); restricts other `/admin/` routes to Tailscale/loopback. |
| `hub-tenant-wildcard.example.com.conf` | Tenant wildcard | Wildcard TLS routing for isolated tenant VanBlog instances. |
| `hub-tenant-friend1.example.com.conf` | Tenant sample | Example single-tenant virtual host template. |
| `notice.example.com.conf` | Notice admin UI | Remote notice/announcement console and Lua API. |
| `magpie.example.com.conf` | AI gateway | Reverse proxy for OpenAI-compatible AI gateway. |
| `ai.example.com.conf` | Managed AI proxy | Optional server-managed AI proxy endpoint. |
| `kuma.example.com.conf` | Uptime Kuma | Monitoring dashboard and status page proxy. |

## Safe Deployment Checklist

1. Ensure no legacy duplicate zone config (e.g. `00_feedback_limit.conf`) exists alongside `00-global-limits.conf`.
2. Update `server_name`, certificate paths (`ssl_certificate` / `ssl_certificate_key`), and upstream addresses if needed.
3. Always validate before reloading:
   ```bash
   docker exec <openresty-container> openresty -t
   docker exec <openresty-container> openresty -s reload
   ```
