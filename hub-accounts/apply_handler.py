#!/usr/bin/env python3
"""二期申请审批 → 自动开通脚本（approve/reject 流程）。

用法（管理员）：
  python3 apply_handler.py list [--status pending]
  python3 apply_handler.py approve <email>          # 仅预览计划（dry-run）
  python3 apply_handler.py approve <email> --run    # 实际执行全链路自动开通
  python3 apply_handler.py reject <email> --note "软件名违规"
"""
from __future__ import annotations

import argparse
import hashlib
import hmac
import html as _html
import http.cookiejar
import json
import os
import secrets
import socket
import subprocess
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import cloudflare_dns  # noqa: E402
import server as hub  # noqa: E402

NGINX_TENANT_DIR = Path(os.environ.get("HUB_NGINX_TENANT_DIR", "/opt/1panel/www/conf.d"))
VANBLOG_APPS_DIR = Path(os.environ.get("HUB_VANBLOG_APPS_DIR", "/data/apps"))
VANBLOG_BASE_PORT = int(os.environ.get("HUB_VANBLOG_BASE_PORT", "3101"))


def _load_env() -> dict[str, str]:
    return hub.load_env_file()


def _load_store(env: dict[str, str]) -> hub.HubAccountsStore:
    master = (env.get("HUB_ACCOUNTS_MASTER_KEY") or "").strip()
    if not master:
        raise SystemExit("HUB_ACCOUNTS_MASTER_KEY must be non-empty")
    data_file = env.get("HUB_ACCOUNTS_DATA_FILE", "/data/hub-accounts/accounts.json")
    return hub.HubAccountsStore(Path(data_file), hub._unb64(master))


def _read_available_memory_mb() -> int:
    try:
        with open("/proc/meminfo", "r", encoding="utf-8") as fh:
            for line in fh:
                if line.startswith("MemAvailable:"):
                    kb = int(line.split()[1])
                    return kb // 1024
    except Exception:
        return 0
    return 0


def _http_json(method: str, url: str, body: dict | None = None, headers: dict[str, str] | None = None) -> tuple[int, dict]:
    raw = json.dumps(body).encode("utf-8") if body is not None else None
    hdrs = {"Content-Type": "application/json", **(headers or {})}
    req = urllib.request.Request(url, data=raw, method=method, headers=hdrs)
    try:
        with urllib.request.urlopen(req, timeout=20) as resp:
            txt = resp.read().decode("utf-8", "replace")
            return resp.status, json.loads(txt) if txt else {}
    except urllib.error.HTTPError as e:
        txt = e.read().decode("utf-8", "replace")
        try:
            return e.code, json.loads(txt)
        except Exception:
            return e.code, {"error": txt[:200]}
    except Exception as e:  # noqa: BLE001
        return 0, {"error": str(e)[:200]}


def _is_local_port_bound(port: int) -> bool:
    try:
        with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as sock:
            sock.settimeout(0.2)
            return sock.connect_ex(("127.0.0.1", port)) == 0
    except OSError:
        return False


def _allocate_tenant_port(store: hub.HubAccountsStore, username: str, env: dict[str, str] | None = None) -> int:
    used_ports: set[int] = set()
    with store._lock:
        for acc_name, acc in store._data.get("accounts", {}).items():
            p = int(acc.get("vanblogPort") or 0)
            if acc_name == username and p > 0:
                return p
            if p > 0:
                used_ports.add(p)
    base_port = int((env or {}).get("HUB_VANBLOG_BASE_PORT", str(VANBLOG_BASE_PORT)))
    port = base_port
    while port in used_ports or _is_local_port_bound(port):
        port += 1
    return port


def _provision_vanblog_and_nginx(username: str, port: int, env: dict[str, str]) -> dict:
    domain = f"{username}.example.com"
    apps_dir = Path(env.get("HUB_VANBLOG_APPS_DIR", str(VANBLOG_APPS_DIR)))
    nginx_dir = Path(env.get("HUB_NGINX_TENANT_DIR", str(NGINX_TENANT_DIR)))
    app_dir = apps_dir / f"vanblog-{username}"
    (app_dir / "data").mkdir(parents=True, exist_ok=True)
    vanblog_image = env.get("VANBLOG_DOCKER_IMAGE", "mereith/van-blog:latest")
    docker_cmd = [
        "docker", "run", "-d",
        "--name", f"vanblog-{username}",
        "--restart", "unless-stopped",
        "--memory", "320m",
        "-p", f"127.0.0.1:{port}:80",
        "-v", f"{app_dir}/data:/app/data",
        "-v", f"vanblog-{username}-static:/app/static",
        "-e", "EMAIL=admin@example.com",
        vanblog_image,
    ]
    inspect = subprocess.run(["docker", "inspect", f"vanblog-{username}"], capture_output=True, text=True)
    if inspect.returncode != 0:
        run_res = subprocess.run(docker_cmd, capture_output=True, text=True)
        if run_res.returncode != 0:
            err_msg = (run_res.stdout + run_res.stderr)[-300:]
            return {"ok": False, "step": "docker_run", "error": err_msg, "detail": err_msg}
    else:
        state_res = subprocess.run(["docker", "inspect", "-f", "{{.State.Running}}", f"vanblog-{username}"], capture_output=True, text=True)
        if state_res.returncode == 0 and state_res.stdout.strip() != "true":
            subprocess.run(["docker", "start", f"vanblog-{username}"], capture_output=True, text=True)

    nginx_dir.mkdir(parents=True, exist_ok=True)
    conf_path = nginx_dir / f"hub-tenant-{domain}.conf"
    prev_conf = conf_path.read_text(encoding="utf-8") if conf_path.exists() else None
    conf_path.write_text(
        f"""server {{
    listen 80;
    listen [::]:80;
    server_name {domain};
    return 301 https://$host$request_uri;
}}
server {{
    listen 443 ssl;
    listen [::]:443 ssl;
    http2 on;
    server_name {domain};
    ssl_certificate /usr/local/openresty/nginx/conf/ssl/wildcard.example.com/fullchain.pem;
    ssl_certificate_key /usr/local/openresty/nginx/conf/ssl/wildcard.example.com/privkey.pem;
    ssl_protocols TLSv1.2 TLSv1.3;
    add_header Strict-Transport-Security "max-age=31536000; includeSubDomains" always;
    client_max_body_size 50m;
    location / {{
        proxy_pass http://127.0.0.1:{port};
        proxy_http_version 1.1;
        proxy_set_header Host $host;
        proxy_set_header X-Real-IP $remote_addr;
        proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for;
        proxy_read_timeout 30s;
    }}
}}
""",
        encoding="utf-8",
    )
    nginx_container = env.get("OPENRESTY_CONTAINER", "1Panel-openresty-web4")
    t_res = subprocess.run(["docker", "exec", nginx_container, "nginx", "-t"], capture_output=True, text=True)
    if t_res.returncode != 0:
        if prev_conf is not None:
            conf_path.write_text(prev_conf, encoding="utf-8")
        else:
            conf_path.unlink(missing_ok=True)
        err_msg = (t_res.stdout + t_res.stderr)[-300:]
        return {"ok": False, "step": "nginx_test", "error": err_msg, "detail": err_msg}
    r_res = subprocess.run(["docker", "exec", nginx_container, "nginx", "-s", "reload"], capture_output=True, text=True)
    if r_res.returncode != 0:
        if prev_conf is not None:
            conf_path.write_text(prev_conf, encoding="utf-8")
        else:
            conf_path.unlink(missing_ok=True)
        err_msg = (r_res.stdout + r_res.stderr)[-300:]
        return {"ok": False, "step": "nginx_reload", "error": err_msg, "detail": err_msg}

    dns_res = {"ok": False, "skipped": True}
    if env.get("CLOUDFLARE_API_TOKEN") and env.get("CLOUDFLARE_ZONE_ID"):
        try:
            dns_res = cloudflare_dns.ensure_record("A", domain, env.get("VPS_PUBLIC_IP", cloudflare_dns.DEFAULT_IP))
        except Exception as e:  # noqa: BLE001
            dns_res = {"ok": False, "error": str(e)[:160]}
        if not dns_res.get("ok"):
            return {"ok": False, "step": "dns", "error": str(dns_res.get("error") or dns_res)[:200], "dns": dns_res}
    return {"ok": True, "domain": domain, "port": port, "dns": dns_res}


def _vanblog_browser_password(username: str, password: str) -> str:
    """VanBlog 管理前端的登录密码哈希链。

    VanBlog 前端在登录/初始化时把明文密码做 sha256 链：Po(e,n)=sha256(lower(e)+sha256(sha256^3(n)+sha256(lower(e))))。
    `/api/admin/init` 会把传入的 password 直接做 encryptPassword 存库；`/api/admin/auth/login`
    也比对 encPassword(传入的 password)。所以服务端调 init/login 必须传这个浏览器端哈希，
    否则网页后台永远登录失败（App 里用的是另一枚 API token，所以 App 博客正常）。
    """
    import hashlib

    def sha(x: str) -> str:
        return hashlib.sha256(x.encode("utf-8")).hexdigest()

    u = (username or "").lower()
    inner = password
    for _ in range(3):
        inner = sha(inner)
    return sha(u + sha(inner + sha(u)))


def _issue_long_lived_vanblog_token(base: str, jwt: str, name: str = "hub-app") -> tuple[str, dict]:
    """用登录 JWT 换取 VanBlog 长期命名 API token，禁止静默回退短期 JWT。"""
    tst, tbody = _http_json("POST", f"{base}/api/admin/token", {"name": name}, {"token": jwt})
    tdata = tbody.get("data") if isinstance(tbody, dict) else None
    api_tok = tdata.strip() if isinstance(tdata, str) else str((tdata or {}).get("token") or "").strip()
    return api_tok, {"status": tst, "body": tbody}


def _provision_vanblog_init_and_token(
    store: hub.HubAccountsStore,
    username: str,
    password: str,
    app_name: str,
    port: int,
    domain: str,
    env: dict[str, str],
) -> dict:
    base = f"http://127.0.0.1:{port}"
    # 等待新启动的 VanBlog 容器监听就绪（最长 ~15s）
    for _ in range(15):
        st, _ = _http_json("GET", f"{base}/api/public/meta")
        if st in (200, 233):
            break
        time.sleep(1)

    display = (app_name or username).strip()[:40] or username
    browser_password = _vanblog_browser_password(username, password)
    init_payload = {
        "user": {"username": username, "password": browser_password, "nickname": display},
        "siteInfo": {
            "author": username,
            "authorLogo": "/logo.svg",
            "authorLogoDark": "/logo.svg",
            "authDesc": display,
            "siteLogo": "/logo.svg",
            "siteLogoDark": "/logo.svg",
            "favicon": "/logo.svg",
            "siteName": display,
            "siteDesc": f"{display} 个人空间",
            "beianNumber": "",
            "beianUrl": "",
            "gaBeianNumber": "",
            "gaBeianUrl": "",
            "gaBeianLogoUrl": "",
            "payAliPay": "",
            "payWechat": "",
            "payAliPayDark": "",
            "payWechatDark": "",
            "since": "2026-01-01T00:00:00.000Z",
            "baseUrl": f"https://{domain}",
            "gaAnalysisId": "",
            "baiduAnalysisId": "",
            "copyrightAggreement": "BY-NC-SA",
            "subMenuOffset": 0,
            "showAdminButton": True,
            "showDonateInfo": False,
            "showFriends": False,
            "showCopyRight": True,
            "showDonateButton": False,
            "showDonateInAbout": False,
            "allowOpenHiddenPostByUrl": False,
            "defaultTheme": "auto",
            "enableCustomizing": True,
            "showRSS": True,
            "openArticleLinksInNewWindow": False,
        },
    }
    ist, ibody = _http_json("POST", f"{base}/api/admin/init", init_payload)
    lst, lbody = _http_json("POST", f"{base}/api/admin/auth/login", {"username": username, "password": browser_password})
    jwt = str((lbody.get("data") or {}).get("token") or lbody.get("token") or "")
    if lst not in (200, 201) or not jwt:
        return {"ok": False, "init_status": ist, "login_status": lst, "init_detail": ibody, "login_detail": lbody}
    api_tok, tok_meta = _issue_long_lived_vanblog_token(base, jwt, name="hub-app")
    if not api_tok:
        return {
            "ok": False,
            "error": "vanblog_long_lived_token_failed",
            "init_status": ist,
            "token_status": tok_meta.get("status"),
            "token_detail": tok_meta.get("body"),
        }
    store.set_service_credential(username, "vanblog", api_tok)
    return {"ok": True, "init_status": ist, "api_token": True}


def _read_store_admin_token(store: hub.HubAccountsStore, service: str) -> str:
    try:
        with store._lock:
            return store.get_service_credential(hub.ADMIN_USERNAME, service)
    except Exception:
        return ""


def _vikunja_find_uid_and_enable(vik_bin: Path, username: str) -> str:
    res = subprocess.run([str(vik_bin), "user", "list"], capture_output=True, text=True, check=False)
    for line in (res.stdout or "").splitlines():
        if "│" in line:
            cols = [c.strip() for c in line.split("│") if c.strip()]
            if len(cols) >= 2 and cols[0].isdigit() and cols[1].lower() == username.lower():
                uid = cols[0]
                subprocess.run([str(vik_bin), "user", "change-status", uid, "-e"], capture_output=True, text=True, check=False)
                return uid
    return ""


def _vikunja_cleanup_orphan_email(store: hub.HubAccountsStore, vik_bin: Path, email: str, target_user: str) -> None:
    clean_email = (email or "").strip().lower()
    if not clean_email or not vik_bin.exists():
        return
    res = subprocess.run([str(vik_bin), "user", "list"], capture_output=True, text=True, check=False)
    for line in (res.stdout or "").splitlines():
        if "│" in line:
            cols = [c.strip() for c in line.split("│") if c.strip()]
            if len(cols) >= 3 and cols[0].isdigit() and cols[0] != "1":
                uid, uname, uemail = cols[0], cols[1], cols[2].lower()
                if uemail == clean_email and uname.lower() != target_user.lower() and not store.has_account(uname):
                    subprocess.run([str(vik_bin), "user", "delete", uid, "-n", "-c"], capture_output=True, text=True, check=False)


def _provision_service_accounts(store: hub.HubAccountsStore, username: str, email: str, password: str, env: dict[str, str]) -> dict:
    results: dict[str, dict] = {}

    # 1. Vikunja：先尝试注册，若关闭开放注册（registration_enabled=false）则调用本地 CLI 创建并激活用户；
    # 若旧注销账号在 Vikunja 残留占用了同一邮箱，先清理非活动孤儿用户再重试；已存在同用户名则先激活并重设密码再登录，避免错密告警邮件。
    vik_base = env.get("HUB_ACCOUNTS_VIKUNJA_BASE_URL", "http://127.0.0.1:3456").rstrip("/")
    st, _ = _http_json("POST", f"{vik_base}/api/v1/register", {"username": username, "email": email, "password": password})
    vik_bin = Path(env.get("VIKUNJA_BIN", "/usr/local/bin/vikunja"))
    if st not in (200, 201) and vik_bin.exists():
        create_res = subprocess.run(
            [str(vik_bin), "user", "create", "-u", username, "-p", password, "-e", email],
            capture_output=True, text=True, check=False,
        )
        uid = _vikunja_find_uid_and_enable(vik_bin, username)
        if create_res.returncode != 0 and not uid:
            _vikunja_cleanup_orphan_email(store, vik_bin, email, username)
            create_res = subprocess.run(
                [str(vik_bin), "user", "create", "-u", username, "-p", password, "-e", email],
                capture_output=True, text=True, check=False,
            )
            uid = _vikunja_find_uid_and_enable(vik_bin, username)
        if create_res.returncode != 0 and uid:
            subprocess.run([str(vik_bin), "user", "reset-password", uid, "-d", "-p", password], capture_output=True, text=True, check=False)
    lst, lbody = _http_json("POST", f"{vik_base}/api/v1/login", {"username": username, "password": password, "long_token": True})
    jwt_tok = str(lbody.get("token") or "")
    if lst != 200 and vik_bin.exists():
        uid = _vikunja_find_uid_and_enable(vik_bin, username)
        if uid:
            subprocess.run([str(vik_bin), "user", "reset-password", uid, "-d", "-p", password], capture_output=True, text=True, check=False)
            lst, lbody = _http_json("POST", f"{vik_base}/api/v1/login", {"username": username, "password": password, "long_token": True})
            jwt_tok = str(lbody.get("token") or "")
    if lst == 200 and jwt_tok:
        final_vik = jwt_tok
        rst, rbody = _http_json("GET", f"{vik_base}/api/v1/routes", None, {"Authorization": f"Bearer {jwt_tok}"})
        if rst == 200 and isinstance(rbody, dict) and rbody:
            # /api/v1/routes 返回 {group: {action: RouteDetail}}，PUT /api/v1/tokens 要求 {group: [action, ...]}
            perms: dict[str, list[str]] = {}
            for group, actions in rbody.items():
                if isinstance(actions, dict) and actions:
                    perms[str(group)] = [str(a) for a in actions.keys()]
                elif isinstance(actions, list) and actions:
                    perms[str(group)] = [str(a) for a in actions]
            if perms:
                tst, tbody = _http_json(
                    "PUT",
                    f"{vik_base}/api/v1/tokens",
                    {"title": "hub-app", "permissions": perms, "expires_at": "2099-01-01T00:00:00Z"},
                    {"Authorization": f"Bearer {jwt_tok}"},
                )
                if tst in (200, 201) and tbody.get("token"):
                    final_vik = str(tbody["token"])
        store.set_service_credential(username, "vikunja", final_vik)
        results["vikunja"] = {"ok": True, "api_token": final_vik.startswith("tk_")}
    else:
        results["vikunja"] = {"ok": False, "status": lst, "detail": lbody}

    # 2. Memos：复用 _provision_memos_only 避免逻辑重复
    results.update(_provision_memos_only(store, username, email, password, env))

    # 3. Magpie AI Gateway：优先使用 MAGPIE_WEB_KEY 登录并签发独立 Caller Key，回退通用 admin key URL
    magpie_web = env.get("MAGPIE_WEB_URL", "http://127.0.0.1:3430").rstrip("/")
    magpie_web_key = env.get("MAGPIE_WEB_KEY", "")
    if magpie_web_key:
        try:
            cj = http.cookiejar.CookieJar()
            opener = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(cj))
            with opener.open(f"{magpie_web}/?k={urllib.parse.quote(magpie_web_key)}", timeout=10) as resp:
                resp.read()
            key_name = f"hub-{username}"
            with opener.open(f"{magpie_web}/api/caller-keys", timeout=10) as resp:
                listed = json.loads(resp.read().decode("utf-8") or "{}")
            existing = next((k for k in listed.get("keys", []) if k.get("name") == key_name and not k.get("off")), None)
            if not existing:
                add_req = urllib.request.Request(
                    f"{magpie_web}/api/caller-keys/add-key",
                    data=json.dumps({"name": key_name}).encode("utf-8"),
                    method="POST", headers={"Content-Type": "application/json"},
                )
                with opener.open(add_req, timeout=10) as resp:
                    listed = json.loads(resp.read().decode("utf-8") or "{}")
                existing = next((k for k in listed.get("keys", []) if k.get("name") == key_name and not k.get("off")), None)
            if existing and existing.get("id"):
                copy_req = urllib.request.Request(
                    f"{magpie_web}/api/caller-keys/copy-key",
                    data=json.dumps({"key": existing["id"]}).encode("utf-8"),
                    method="POST", headers={"Content-Type": "application/json"},
                )
                with opener.open(copy_req, timeout=10) as resp:
                    copied = json.loads(resp.read().decode("utf-8") or "{}")
                akey = str(copied.get("secret") or "")
                if akey:
                    store.set_service_credential(username, "ai_gateway", akey)
                results["ai_gateway"] = {"ok": bool(akey), "reused_or_created": True}
            else:
                results["ai_gateway"] = {"ok": False, "error": "magpie_key_id_missing"}
        except Exception as e:  # noqa: BLE001
            results["ai_gateway"] = {"ok": False, "error": str(e)[:160]}
    else:
        ai_admin_url = env.get("AI_GATEWAY_ADMIN_KEY_URL", "")
        ai_admin_token = env.get("AI_GATEWAY_ADMIN_TOKEN", "")
        if ai_admin_url and ai_admin_token:
            ast, abody = _http_json(
                "POST",
                ai_admin_url,
                {"name": f"hub-{username}", "rpmLimit": 30, "owner": username},
                {"Authorization": f"Bearer {ai_admin_token}"},
            )
            akey = str(abody.get("key") or abody.get("token") or "")
            if ast in (200, 201) and akey:
                store.set_service_credential(username, "ai_gateway", akey)
                results["ai_gateway"] = {"ok": True}
            else:
                results["ai_gateway"] = {"ok": False, "status": ast, "detail": abody}
        else:
            results["ai_gateway"] = {"ok": False, "skipped": "MAGPIE_WEB_KEY not configured"}
    return results


def _provision_memos_only(store: hub.HubAccountsStore, username: str, email: str, password: str, env: dict[str, str]) -> dict:
    """2026-12-18 用户反馈：新账号要「日记直接登录着」→ 审批时恢复 Memos 建号 + 个人 PAT。"""
    results: dict[str, dict] = {}
    # 2. Memos：创建 USER 账号并签发个人 PAT
    memos_base = env.get("HUB_ACCOUNTS_MEMOS_BASE_URL", "http://127.0.0.1:5230").rstrip("/")
    memos_admin_pat = env.get("MEMOS_ADMIN_TOKEN", "") or _read_store_admin_token(store, "memos")
    if memos_admin_pat:
        mst, _ = _http_json(
            "POST",
            f"{memos_base}/api/v1/users",
            {"username": username, "email": email, "password": password, "role": "USER"},
            {"Authorization": f"Bearer {memos_admin_pat}"},
        )
        if mst not in (200, 201, 409) and email:
            # 若此前已注销账号仍在 Memos 占用同一邮箱，先删掉非活跃孤儿 USER 后重试建号
            ust, ubody = _http_json("GET", f"{memos_base}/api/v1/users", None, {"Authorization": f"Bearer {memos_admin_pat}"})
            if ust == 200 and isinstance(ubody, dict):
                for urow in ubody.get("users", []) or []:
                    u_email = str(urow.get("email") or "").strip().lower()
                    u_name = str(urow.get("username") or "").strip()
                    u_role = str(urow.get("role") or "").upper()
                    if u_email == email.strip().lower() and u_role != "ADMIN" and u_name.lower() != username.lower() and not store.has_account_ci(u_name):
                        _http_json("DELETE", f"{memos_base}/api/v1/users/{urllib.parse.quote(u_name)}", None, {"Authorization": f"Bearer {memos_admin_pat}"})
                mst, _ = _http_json(
                    "POST",
                    f"{memos_base}/api/v1/users",
                    {"username": username, "email": email, "password": password, "role": "USER"},
                    {"Authorization": f"Bearer {memos_admin_pat}"},
                )
        if mst == 409:
            # 保护已有账号：禁止覆盖 Memos ADMIN 或无关用户的密码
            if username.lower() == hub.ADMIN_USERNAME.lower():
                return {"memos": {"ok": False, "error": "memos_username_conflict_protected"}}
            est, ebody = _http_json(
                "GET",
                f"{memos_base}/api/v1/users/{urllib.parse.quote(username)}",
                None,
                {"Authorization": f"Bearer {memos_admin_pat}"},
            )
            if est != 200 or not isinstance(ebody, dict):
                return {"memos": {"ok": False, "error": "memos_username_conflict_protected", "status": est}}
            existing_role = str(ebody.get("role") or "").upper()
            existing_email = str(ebody.get("email") or "").strip().lower()
            if existing_role == "ADMIN" or (existing_email and email and existing_email != email.strip().lower()):
                return {"memos": {"ok": False, "error": "memos_username_conflict_protected"}}
            _http_json(
                "PATCH",
                f"{memos_base}/api/v1/users/{urllib.parse.quote(username)}?updateMask=password",
                {"password": password},
                {"Authorization": f"Bearer {memos_admin_pat}"},
            )
        pat_tok = ""
        if mst in (200, 201, 409):
            signin_raw = json.dumps({"passwordCredentials": {"username": username, "password": password}}).encode("utf-8")
            req_in = urllib.request.Request(
                f"{memos_base}/api/v1/auth/signin",
                data=signin_raw, method="POST",
                headers={"Content-Type": "application/json"},
            )
            try:
                with urllib.request.urlopen(req_in, timeout=10) as sr:
                    set_cookies = sr.headers.get_all("Set-Cookie") or []
                    cookie_hdr = "; ".join(c.split(";", 1)[0] for c in set_cookies if "=" in c)
                    sbody = json.loads(sr.read().decode("utf-8") or "{}")
                pat_hdrs = {"Content-Type": "application/json"}
                if cookie_hdr:
                    pat_hdrs["Cookie"] = cookie_hdr
                if sbody.get("accessToken"):
                    pat_hdrs["Authorization"] = f"Bearer {sbody['accessToken']}"
                pat_raw = json.dumps({"description": "hub-app"}).encode("utf-8")
                req_pat = urllib.request.Request(
                    f"{memos_base}/api/v1/users/{urllib.parse.quote(username)}/personalAccessTokens",
                    data=pat_raw, method="POST", headers=pat_hdrs,
                )
                with urllib.request.urlopen(req_pat, timeout=10) as pr:
                    pat_resp = json.loads(pr.read().decode("utf-8") or "{}")
                pat_tok = str(pat_resp.get("token") or "")
            except Exception as e:  # noqa: BLE001
                results["memos_err"] = str(e)[:160]
                pat_tok = ""
            if pat_tok:
                store.set_service_credential(username, "memos", pat_tok)
        results["memos"] = {"ok": mst in (200, 201, 409) and bool(pat_tok), "status": mst, "has_pat": bool(pat_tok)}
    else:
        results["memos"] = {"ok": False, "skipped": "MEMOS_ADMIN_TOKEN not configured"}
    return results


def _provision_ai_gateway_only(store: hub.HubAccountsStore, username: str, env: dict[str, str]) -> dict:
    """C10（修订版）：审批开通只下发 AI 凭据；不再代建 Vikunja/Memos 账号。"""
    results: dict[str, dict] = {}
    # 3. Magpie AI Gateway：优先使用 MAGPIE_WEB_KEY 登录并签发独立 Caller Key，回退通用 admin key URL
    magpie_web = env.get("MAGPIE_WEB_URL", "http://127.0.0.1:3430").rstrip("/")
    magpie_web_key = env.get("MAGPIE_WEB_KEY", "")
    if magpie_web_key:
        try:
            cj = http.cookiejar.CookieJar()
            opener = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(cj))
            with opener.open(f"{magpie_web}/?k={urllib.parse.quote(magpie_web_key)}", timeout=10) as resp:
                resp.read()
            key_name = f"hub-{username}"
            with opener.open(f"{magpie_web}/api/caller-keys", timeout=10) as resp:
                listed = json.loads(resp.read().decode("utf-8") or "{}")
            existing = next((k for k in listed.get("keys", []) if k.get("name") == key_name and not k.get("off")), None)
            if not existing:
                add_req = urllib.request.Request(
                    f"{magpie_web}/api/caller-keys/add-key",
                    data=json.dumps({"name": key_name}).encode("utf-8"),
                    method="POST", headers={"Content-Type": "application/json"},
                )
                with opener.open(add_req, timeout=10) as resp:
                    listed = json.loads(resp.read().decode("utf-8") or "{}")
                existing = next((k for k in listed.get("keys", []) if k.get("name") == key_name and not k.get("off")), None)
            if existing and existing.get("id"):
                copy_req = urllib.request.Request(
                    f"{magpie_web}/api/caller-keys/copy-key",
                    data=json.dumps({"key": existing["id"]}).encode("utf-8"),
                    method="POST", headers={"Content-Type": "application/json"},
                )
                with opener.open(copy_req, timeout=10) as resp:
                    copied = json.loads(resp.read().decode("utf-8") or "{}")
                akey = str(copied.get("secret") or "")
                if akey:
                    store.set_service_credential(username, "ai_gateway", akey)
                results["ai_gateway"] = {"ok": bool(akey), "reused_or_created": True}
            else:
                results["ai_gateway"] = {"ok": False, "error": "magpie_key_id_missing"}
        except Exception as e:  # noqa: BLE001
            results["ai_gateway"] = {"ok": False, "error": str(e)[:160]}
    else:
        ai_admin_url = env.get("AI_GATEWAY_ADMIN_KEY_URL", "")
        ai_admin_token = env.get("AI_GATEWAY_ADMIN_TOKEN", "")
        if ai_admin_url and ai_admin_token:
            ast, abody = _http_json(
                "POST",
                ai_admin_url,
                {"name": f"hub-{username}", "rpmLimit": 30, "owner": username},
                {"Authorization": f"Bearer {ai_admin_token}"},
            )
            akey = str(abody.get("key") or abody.get("token") or "")
            if ast in (200, 201) and akey:
                store.set_service_credential(username, "ai_gateway", akey)
                results["ai_gateway"] = {"ok": True}
            else:
                results["ai_gateway"] = {"ok": False, "status": ast, "detail": abody}
        else:
            results["ai_gateway"] = {"ok": False, "skipped": "MAGPIE_WEB_KEY not configured"}
    return results


# B6：待办板块内登录 --- 允许的权限组（只含待办相关，不再给全权限 2099）
TODO_PERMISSION_GROUPS = (
    "projects", "tasks", "labels", "task_comments", "task_attachments", "assignees",
    "comments", "filters", "saved_filters", "kanban", "subscriptions", "teams", "info",
    "notifications", "reactions", "batch",
)


def _narrow_todo_permissions(routes_body: object) -> dict[str, list[str]]:
    perms: dict[str, list[str]] = {}
    if not isinstance(routes_body, dict):
        return perms
    for group, actions in routes_body.items():
        if str(group) not in TODO_PERMISSION_GROUPS:
            continue
        if isinstance(actions, dict) and actions:
            perms[str(group)] = [str(a) for a in actions.keys()]
        elif isinstance(actions, list) and actions:
            perms[str(group)] = [str(a) for a in actions]
    return perms


def todo_login(username: str, email: str, password: str, env: dict[str, str], create_if_missing: bool = False) -> dict:
    """B6：待办板块内登录。账号密码 → Vikunja 登录接口取 JWT → 仅待办权限组的 tk_ token。

    私有数据库：账号不存在时先走注册接口，注册关闭则回退服务端 CLI 建号；不返回 JWT，
    只返回收窄后的 tk_，由 App 存本地安全存储（不露底层软件名）。
    """
    clean_user = (username or "").strip()
    if not clean_user or not password:
        return {"ok": False, "error": "username_password_required"}
    vik_base = env.get("HUB_ACCOUNTS_VIKUNJA_BASE_URL", "http://127.0.0.1:3456").rstrip("/")
    vik_bin = Path(env.get("VIKUNJA_BIN", "/usr/local/bin/vikunja"))
    created = False
    lst, lbody = _http_json("POST", f"{vik_base}/api/v1/login",
                            {"username": clean_user, "password": password, "long_token": True})
    if lst != 200 and create_if_missing:
        rst, _ = _http_json("POST", f"{vik_base}/api/v1/register",
                            {"username": clean_user, "email": email, "password": password})
        if rst not in (200, 201) and vik_bin.exists():
            subprocess.run(
                [str(vik_bin), "user", "create", "-u", clean_user, "-p", password, "-e", email],
                capture_output=True, text=True, check=False,
            )
            _vikunja_find_uid_and_enable(vik_bin, clean_user)
        created = True
        lst, lbody = _http_json("POST", f"{vik_base}/api/v1/login",
                                {"username": clean_user, "password": password, "long_token": True})
    jwt_tok = str((lbody or {}).get("token") or "")
    if lst != 200 or not jwt_tok:
        return {"ok": False, "error": "login_failed", "created": created}

    rst, rbody = _http_json("GET", f"{vik_base}/api/v1/routes", None,
                            {"Authorization": f"Bearer {jwt_tok}"})
    perms = _narrow_todo_permissions(rbody if rst == 200 else {})
    if not perms:
        # routes 不可用时退回最小待办权限组，绝不回退成全权限
        perms = {"projects": ["read_all", "create", "update", "delete"], "tasks": ["read_all", "create", "update", "delete"]}
    tst, tbody = _http_json(
        "PUT",
        f"{vik_base}/api/v1/tokens",
        {"title": "hub-app", "permissions": perms, "expires_at": "2099-01-01T00:00:00Z"},
        {"Authorization": f"Bearer {jwt_tok}"},
    )
    token = str((tbody or {}).get("token") or "")
    if tst not in (200, 201) or not token:
        return {"ok": False, "error": "token_create_failed", "status": tst, "created": created}

    # 私有数据库的新账号，其默认项目不是主库的 1（Vikunja 给新用户自动建 "Inbox"，id 自增）。
    # App 建单原写死 projectId=1 → 权限/归属不对 → 建单失败进离线队列。这里把默认项目 id 返回给 App。
    project_id = 0
    pst, pbody = _http_json("GET", f"{vik_base}/api/v1/projects", None,
                            {"Authorization": f"Bearer {jwt_tok}"})
    if pst == 200:
        items = pbody if isinstance(pbody, list) else (pbody.get("items") if isinstance(pbody, dict) else None) or []
        for item in items:
            if isinstance(item, dict) and item.get("id"):
                if str(item.get("title") or "").lower() == "inbox":
                    project_id = int(item["id"])
                    break
                if not project_id:
                    project_id = int(item["id"])
    if not project_id:
        cst, cbody = _http_json("POST", f"{vik_base}/api/v1/projects", {"title": "Inbox"},
                                {"Authorization": f"Bearer {jwt_tok}"})
        if cst in (200, 201) and isinstance(cbody, dict):
            project_id = int(cbody.get("id") or 0)
    return {"ok": True, "token": token, "created": created, "groups": sorted(perms.keys()), "projectId": project_id}


def _build_welcome_email_html(
    username: str,
    password_to_use: str,
    user_chosen_password: bool,
) -> str:
    """欢迎邮件正文：登录信息 + 专属站点 + 博客登录账号密码。

    2026-12-18 用户拍板：AI 凭据改 App 内置；博客访问凭据无用，不再随邮件下发。
    """
    safe_user = _html.escape(username, quote=True)
    safe_pw = _html.escape(password_to_use, quote=True)
    pw_line = (
        "请使用你在提交申请时设置的密码登录。"
        if user_chosen_password
        else f"初始密码：<b>{safe_pw}</b><br/>请在 App 登录后尽快修改密码。"
    )
    blog_password_line = (
        "博客登录密码：与你在提交申请时设置的密码相同"
        if user_chosen_password
        else f"博客登录密码：<b>{safe_pw}</b>"
    )
    blog_line = (
        f"<p><b>你的专属博客</b><br/>"
        f"博客地址：<code>https://{safe_user}.example.com</code><br/>"
        f"博客后台：<code>https://{safe_user}.example.com/admin</code><br/>"
        f"博客登录账号：<b>{safe_user}</b><br/>{blog_password_line}</p>"
    )
    return (
        f"<p>你好，你的专属账号已审批通过！</p>"
        f"<p>登录用户名：<b>{safe_user}</b><br/>{pw_line}</p>"
        f"<p>专属站点：<code>https://{safe_user}.example.com</code></p>"
        f"{blog_line}"
    )


def approve_application(store: hub.HubAccountsStore, email: str, note: str = "", run: bool = False, env: dict[str, str] | None = None, progress=None, resume: bool = False) -> tuple[int, dict]:
    env = env or {}
    clean_email = hub.normalize_email(email)
    apps = store.list_applications()
    target = next((a for a in apps if a.get("email") == clean_email), None)
    if not target:
        return 1, {"ok": False, "error": "application not found"}
    username = target["username"]
    if not hub.VALID_USERNAME_RE.match(username) or username.startswith("-") or username.endswith("-"):
        return 1, {"ok": False, "error": "invalid_username"}
    normalized_sub = username.lower().replace("_", "-")
    if username.lower() in store.RESERVED_SUBDOMAINS or normalized_sub in store.RESERVED_SUBDOMAINS:
        return 1, {"ok": False, "error": "reserved_prefix"}
    if run and not resume and target.get("status") == "approved" and store.has_account(username):
        return 1, {"ok": False, "error": "already_approved"}
    brand = {
        "appName": (target.get("appName") or "").strip() or username,
        "color": target.get("color", ""),
        "iconPath": target.get("iconPath", ""),
    }
    chosen_pw = store.peek_application_password(clean_email) if hasattr(store, "peek_application_password") else None
    user_chosen_password = bool(chosen_pw)
    password_to_use = chosen_pw or secrets.token_urlsafe(18)
    port = _allocate_tenant_port(store, username, env)
    steps: list[dict] = [
        {"step": "create_hub_account", "username": username, "password_set": True, "user_chosen_password": user_chosen_password},
        {"step": "vanblog_container", "subdomain": f"{username}.example.com", "port": port, "planned": not run},
        {"step": "vanblog_init", "planned": not run},
        {"step": "brand_config", "appName": brand["appName"], "color": brand["color"], "iconPath": brand["iconPath"], "planned": not run},
    ]

    if not run:
        return 0, {
            "ok": True,
            "dryRun": True,
            "username": username,
            "subdomain": f"{username}.example.com",
            "userChosenPassword": user_chosen_password,
            "steps": steps,
        }

    provision_detail: dict = {}
    vanblog_ok = False
    vanblog_init_ok = False
    memos_ok = False
    try:
        avail_mb = _read_available_memory_mb()
        if avail_mb and avail_mb < 300:
            return 2, {"ok": False, "error": "capacity_threshold", "availableMb": avail_mb, "thresholdMb": 300}
        if progress is not None:
            progress("create_hub_account", "running", "")
        if not store.has_account(username):
            store.provision_account(username, password_to_use, {}, account_type="friend")
        store.set_account_email(username, clean_email)
        store.set_account_type(username, "friend")
        store.set_brand_config(username, brand)
        with store._lock:
            acc = store._data.get("accounts", {}).get(username)
            if acc is not None:
                acc["vanblogPort"] = port
            store._save()
        if progress is not None:
            progress("create_hub_account", "done", "")

        if progress is not None:
            progress("vanblog_container", "running", "")
        provision_detail["vanblog"] = _provision_vanblog_and_nginx(username, port, env)
        vanblog_ok = bool(provision_detail["vanblog"].get("ok"))
        if progress is not None:
            progress("vanblog_container", "done" if provision_detail["vanblog"].get("ok") else "failed", str(provision_detail["vanblog"].get("error", ""))[:200])
        if vanblog_ok:
            if progress is not None:
                progress("vanblog_init", "running", "")
            provision_detail["vanblog_init"] = _provision_vanblog_init_and_token(
                store, username, password_to_use, brand.get("appName", ""), port, f"{username}.example.com", env
            )
            if progress is not None:
                progress("vanblog_init", "done" if provision_detail["vanblog_init"].get("ok") else "failed", str(provision_detail["vanblog_init"].get("error", ""))[:200])
            vanblog_init_ok = bool(provision_detail["vanblog_init"].get("ok"))
        if progress is not None:
            progress("memos_account", "running", "")
        provision_detail["memos"] = _provision_memos_only(store, username, clean_email, password_to_use, env)
        memos_ok = bool((provision_detail["memos"].get("memos") or {}).get("ok"))
        if progress is not None:
            progress("memos_account", "done" if memos_ok else "failed", str(provision_detail["memos"].get("memos") or {})[:200])
        # 2026-12-18 用户拍板：AI 凭据改 App 内置，审批不再生成/邮件下发 AI key
        all_ok = vanblog_ok and vanblog_init_ok and memos_ok
        if not all_ok:
            # C10：全部验证通过才发欢迎邮件；失败保留申请为 pending 供重试/补绑
            if progress is not None:
                progress("welcome_email", "skipped", "provision_failed")
            return 2, {"ok": False, "error": "provision_failed", "detail": provision_detail,
                       "failedSteps": {
                           "vanblog_container": vanblog_ok,
                           "vanblog_init": vanblog_init_ok,
                           "memos_account": memos_ok,
                       }}
        email_status = "skipped"
        if env.get("RESEND_API_KEY"):
            email_res = hub.send_resend_email(
                env["RESEND_API_KEY"],
                clean_email,
                "LiuKoushuiHub 账号已开通",
                _build_welcome_email_html(username, password_to_use, user_chosen_password),
                env.get("HUB_ACCOUNTS_MAIL_FROM", "admin@example.com"),
            )
            provision_detail["welcome_email"] = email_res
            if not email_res.get("ok"):
                if progress is not None:
                    progress("welcome_email", "failed", str(email_res.get("error", ""))[:200])
                return 2, {"ok": False, "error": "welcome_email_failed", "detail": provision_detail}
            email_status = "done"
        # 仅在全部开通步骤及邮件发送成功后销毁申请密码信封印录
        if hasattr(store, "clear_application_password"):
            store.clear_application_password(clean_email)
    except Exception:
        raise

    review = store.review_application(clean_email, "approved", note)
    if progress is not None:
        progress("review_approved", "done", "")
        progress("welcome_email", email_status, "no_resend_key" if email_status == "skipped" else "")
    return 0, {
        "ok": True,
        "review": review,
        "username": username,
        "subdomain": f"{username}.example.com",
        "userChosenPassword": user_chosen_password,
        "steps": steps,
        "detail": provision_detail,
    }


def _daemon_base_url(env: dict[str, str]) -> str:
    return env.get("HUB_ACCOUNTS_LOCAL_URL", "http://127.0.0.1:8787").rstrip("/")


def _daemon_alive(base_url: str) -> bool:
    try:
        with urllib.request.urlopen(f"{base_url}/api/hub-accounts/health", timeout=1.5) as resp:
            return resp.status == 200
    except Exception:
        return False


def _daemon_admin_call(method: str, base_url: str, path: str, env: dict[str, str], body: dict | None = None) -> tuple[int, dict]:
    admin_tok = env.get("HUB_ACCOUNTS_ADMIN_TOKEN", "")
    signing = env.get("HUB_ACCOUNTS_SIGNING_SECRET", "")
    hdrs: dict[str, str] = {"Authorization": f"Bearer {admin_tok}"}
    raw: bytes | None = None
    if body is not None:
        raw_str = json.dumps(body, ensure_ascii=False, separators=(",", ":"))
        raw = raw_str.encode("utf-8")
        hdrs["Content-Type"] = "application/json"
        if signing:
            hdrs["X-Hub-Signature"] = hmac.new(signing.encode(), raw, hashlib.sha256).hexdigest()
    req = urllib.request.Request(f"{base_url}{path}", data=raw, method=method, headers=hdrs)
    try:
        with urllib.request.urlopen(req, timeout=90) as resp:
            return resp.status, json.loads(resp.read().decode("utf-8") or "{}")
    except urllib.error.HTTPError as e:
        txt = e.read().decode("utf-8", "replace")
        try:
            return e.code, json.loads(txt)
        except Exception:
            return e.code, {"ok": False, "error": txt[:200]}


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("action", choices=["list", "approve", "reject"])
    ap.add_argument("email", nargs="?")
    ap.add_argument("--status", default=None)
    ap.add_argument("--note", default="")
    ap.add_argument("--run", action="store_true")
    args = ap.parse_args()
    env = _load_env()
    base_url = _daemon_base_url(env)
    use_daemon = bool(env.get("HUB_ACCOUNTS_ADMIN_TOKEN")) and _daemon_alive(base_url)

    if use_daemon:
        if args.action == "list":
            q = f"?status={urllib.parse.quote(args.status)}" if args.status else ""
            st, data = _daemon_admin_call("GET", base_url, f"/api/hub-accounts/admin/applications{q}", env)
            if st != 200 or not data.get("ok"):
                print(json.dumps(data, ensure_ascii=False, indent=2))
                return 1
            print(json.dumps(data.get("applications", []), ensure_ascii=False, indent=2))
            return 0
        email = hub.normalize_email(args.email or "")
        if args.action == "reject":
            st, data = _daemon_admin_call(
                "POST", base_url, "/api/hub-accounts/admin/review", env,
                {"email": email, "decision": "rejected", "note": args.note, "provision": False},
            )
            print(json.dumps(data, ensure_ascii=False, indent=2))
            return 0 if st == 200 and data.get("ok") else 1
        if not args.run:
            # dry-run 模式仅预览，禁止向守护进程提交 approved 写请求
            store = _load_store(env)
            code, out = approve_application(store, email, args.note, run=False, env=env)
            print(json.dumps(out, ensure_ascii=False, indent=2))
            return code
        st, data = _daemon_admin_call(
            "POST", base_url, "/api/hub-accounts/admin/review", env,
            {"email": email, "decision": "approved", "note": args.note, "provision": True},
        )
        print(json.dumps(data, ensure_ascii=False, indent=2))
        return 0 if st in (200, 202) and data.get("ok") else 1

    store = _load_store(env)
    if args.action == "list":
        print(json.dumps(store.list_applications(args.status), ensure_ascii=False, indent=2))
        return 0
    email = hub.normalize_email(args.email or "")
    if args.action == "reject":
        res = store.review_application(email, "rejected", args.note)
        if res.get("ok") and env.get("RESEND_API_KEY"):
            safe_note = _html.escape(args.note or "请修改后重新申请", quote=True)
            hub.send_resend_email(
                env["RESEND_API_KEY"],
                email,
                "LiuKoushuiHub 账号申请未通过",
                f"<p>你的申请暂未通过：{safe_note}。可在 App 内重新提交申请。</p>",
                env.get("HUB_ACCOUNTS_MAIL_FROM", "admin@example.com"),
            )
        print(json.dumps(res, ensure_ascii=False))
        return 0 if res.get("ok") else 1

    code, out = approve_application(store, email, args.note, run=args.run, env=env)
    print(json.dumps(out, ensure_ascii=False, indent=2))
    return code


if __name__ == "__main__":
    raise SystemExit(main())
