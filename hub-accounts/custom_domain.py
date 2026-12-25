#!/usr/bin/env python3
"""2.4.2 自有域名 CNAME 校验 + 自动签证（acme.sh webroot）。

用法（管理员，VPS 上运行）：
  python3 custom_domain.py verify example.com
  python3 custom_domain.py issue example.com --username friend1
"""
from __future__ import annotations
import argparse, json, re, subprocess, sys
from pathlib import Path
sys.path.insert(0, str(Path(__file__).resolve().parent))
import cloudflare_dns

SSL_DIR = Path("/opt/1panel/apps/openresty/openresty/conf/ssl")
NGINX_DIR = Path("/opt/1panel/www/conf.d")
_USER_RE = re.compile(r"^[A-Za-z0-9_-]{1,32}$")


def verify(domain: str) -> dict:
    r = cloudflare_dns.verify_custom_domain(domain)
    if not r.get("ok"):
        r["hint"] = "在域名商处添加 CNAME 指向 example.com 后重试"
    return r


def issue(domain: str, username: str) -> dict:
    d_clean = (domain or "").strip().lower().rstrip(".")
    u_clean = (username or "").strip()
    if not cloudflare_dns.is_valid_domain(d_clean):
        return {"ok": False, "step": "validate", "error": "invalid_domain"}
    if u_clean and not _USER_RE.match(u_clean):
        return {"ok": False, "step": "validate", "error": "invalid_username"}
    v = verify(d_clean)
    if not v.get("ok"):
        return {"ok": False, "step": "verify", "detail": v}
    try:
        r = subprocess.run(
            ["/root/.acme.sh/acme.sh", "--issue", "-d", d_clean, "--webroot",
             "/opt/1panel/apps/openresty/openresty/root", "--keylength", "ec-256"],
            capture_output=True, text=True, timeout=180)
    except subprocess.TimeoutExpired:
        return {"ok": False, "step": "acme", "error": "timeout"}
    if r.returncode != 0:
        return {"ok": False, "step": "acme", "detail": r.stdout[-400:] + r.stderr[-400:]}
    dest = (SSL_DIR / f"custom-{d_clean}").resolve()
    if dest.parent != SSL_DIR.resolve():
        return {"ok": False, "step": "validate", "error": "invalid_path"}
    dest.mkdir(parents=True, exist_ok=True)
    import os
    nginx_container = os.environ.get("OPENRESTY_CONTAINER", "1Panel-openresty-web4")
    try:
        inst = subprocess.run(
            ["/root/.acme.sh/acme.sh", "--install-cert", "-d", d_clean, "--ecc",
             "--key-file", str(dest / "privkey.pem"), "--fullchain-file", str(dest / "fullchain.pem"),
             "--reloadcmd", f"docker exec {nginx_container} nginx -s reload"],
            capture_output=True, text=True, timeout=120)
    except subprocess.TimeoutExpired:
        return {"ok": False, "step": "install", "error": "timeout"}
    if inst.returncode != 0:
        return {"ok": False, "step": "install", "detail": inst.stdout[-300:] + inst.stderr[-300:]}
    conf = (NGINX_DIR / f"hub-custom-{d_clean}.conf").resolve()
    if conf.parent != NGINX_DIR.resolve():
        return {"ok": False, "step": "validate", "error": "invalid_path"}
    prev_conf = conf.read_text(encoding="utf-8") if conf.exists() else None
    owner_json = json.dumps({"ok": True, "owner": u_clean}, ensure_ascii=False)
    conf.write_text(f"""server {{
    listen 80;
    listen [::]:80;
    server_name {d_clean};
    return 301 https://$host$request_uri;
}}
server {{
    listen 443 ssl;
    listen [::]:443 ssl;
    http2 on;
    server_name {d_clean};
    ssl_certificate /usr/local/openresty/nginx/conf/ssl/custom-{d_clean}/fullchain.pem;
    ssl_certificate_key /usr/local/openresty/nginx/conf/ssl/custom-{d_clean}/privkey.pem;
    ssl_protocols TLSv1.2 TLSv1.3;
    add_header Strict-Transport-Security "max-age=31536000; includeSubDomains" always;
    location / {{
        default_type application/json;
        return 200 '{owner_json}';
    }}
}}
""", encoding="utf-8")
    test_res = subprocess.run(["docker", "exec", nginx_container, "nginx", "-t"], capture_output=True, text=True)
    if test_res.returncode != 0:
        if prev_conf is not None:
            conf.write_text(prev_conf, encoding="utf-8")
        elif conf.exists():
            conf.unlink()
        return {"ok": False, "step": "nginx_test", "detail": (test_res.stdout + test_res.stderr)[-400:]}
    reload_res = subprocess.run(["docker", "exec", nginx_container, "nginx", "-s", "reload"], capture_output=True, text=True)
    if reload_res.returncode != 0:
        if prev_conf is not None:
            conf.write_text(prev_conf, encoding="utf-8")
        elif conf.exists():
            conf.unlink()
        return {"ok": False, "step": "nginx_reload", "detail": (reload_res.stdout + reload_res.stderr)[-400:]}
    return {"ok": True, "domain": d_clean, "cert": str(dest), "nginx": str(conf)}


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("action", choices=["verify", "issue"])
    ap.add_argument("domain")
    ap.add_argument("--username", default="")
    a = ap.parse_args()
    res = verify(a.domain) if a.action == "verify" else issue(a.domain, a.username)
    print(json.dumps(res, ensure_ascii=False))
    return 0 if res.get("ok") else 1


if __name__ == "__main__":
    raise SystemExit(main())
