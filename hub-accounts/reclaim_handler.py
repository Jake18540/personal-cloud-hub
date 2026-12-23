#!/usr/bin/env python3
"""2.5.5 注销回收脚本（管理员确认后）：hub 账号删除 + 停容器+删卷+释放子域名（--run 才实际执行）。"""
from __future__ import annotations

import argparse
import hashlib
import hmac
import json
import os
import shutil
import subprocess
import sys
import time
import urllib.error
import urllib.request
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import cloudflare_dns  # noqa: E402
import server as hub  # noqa: E402

NGINX_TENANT_DIR = Path(os.environ.get("HUB_NGINX_TENANT_DIR", "/opt/1panel/www/conf.d"))
VANBLOG_APPS_DIR = Path(os.environ.get("HUB_VANBLOG_APPS_DIR", "/data/apps"))
TENANT_BACKUPS_DIR = Path(os.environ.get("HUB_TENANT_BACKUPS_DIR", "/data/backups/tenants"))


def _load_env() -> dict[str, str]:
    env_path = Path(os.environ.get("HUB_ACCOUNTS_ENV_FILE", "/etc/hub-accounts/hub-accounts.env"))
    env: dict[str, str] = {}
    if env_path.exists():
        for line in env_path.read_text(encoding="utf-8").splitlines():
            if "=" in line and not line.lstrip().startswith("#"):
                k, v = line.split("=", 1)
                clean_v = v.strip()
                if len(clean_v) >= 2 and clean_v[0] == clean_v[-1] and clean_v[0] in ('"', "'"):
                    clean_v = clean_v[1:-1]
                env[k.strip()] = clean_v
    for k, v in os.environ.items():
        clean_v = v.strip()
        if len(clean_v) >= 2 and clean_v[0] == clean_v[-1] and clean_v[0] in ('"', "'"):
            clean_v = clean_v[1:-1]
        env.setdefault(k, clean_v)
    return env


def _store(env: dict[str, str]) -> hub.HubAccountsStore:
    data_file = env.get("HUB_ACCOUNTS_DATA_FILE", "/data/hub-accounts/accounts.json")
    return hub.HubAccountsStore(data_file, hub._unb64(env["HUB_ACCOUNTS_MASTER_KEY"]))


def _cleanup_runtime_artifacts(username: str, env: dict[str, str]) -> dict:
    detail: dict = {}
    docker_results: list[dict] = []
    for cmd in (
        ["docker", "stop", f"vanblog-{username}"],
        ["docker", "rm", f"vanblog-{username}"],
        ["docker", "volume", "rm", f"vanblog-{username}-static"],
    ):
        res = subprocess.run(cmd, capture_output=True, text=True, check=False)
        docker_results.append({"cmd": " ".join(cmd), "rc": res.returncode})
    detail["docker"] = docker_results

    try:
        detail["dns"] = cloudflare_dns.delete_record(f"{username}.example.com")
    except Exception as e:  # noqa: BLE001
        detail["dns"] = {"ok": False, "skipped": str(e)[:120]}

    # 备份保留期：先把租户数据目录打包进 /data/backups/tenants/ 保留 5 天后由定时任务清理，再移除活动目录
    src = VANBLOG_APPS_DIR / f"vanblog-{username}"
    if src.exists():
        TENANT_BACKUPS_DIR.mkdir(parents=True, exist_ok=True)
        archive_path = TENANT_BACKUPS_DIR / f"vanblog-{username}-{int(time.time())}.tar.gz"
        tar_res = subprocess.run(["tar", "-czf", str(archive_path), str(src)], capture_output=True, text=True, check=False)
        detail["backup"] = {"archive": str(archive_path), "rc": tar_res.returncode}
        if tar_res.returncode == 0:
            shutil.rmtree(src, ignore_errors=True)

    conf_file = NGINX_TENANT_DIR / f"hub-tenant-{username}.example.com.conf"
    if conf_file.exists():
        conf_file.unlink(missing_ok=True)
        nginx_container = env.get("OPENRESTY_CONTAINER", "1Panel-openresty-web4")
        subprocess.run(["docker", "exec", nginx_container, "nginx", "-s", "reload"], capture_output=True, text=True, check=False)
        detail["nginx_removed"] = str(conf_file)

    # 同步清理 Vikunja 与 Memos 上的用户，防止同一邮箱再次注册时邮箱唯一约束冲突
    vik_bin = Path(env.get("VIKUNJA_BIN", "/usr/local/bin/vikunja"))
    if vik_bin.exists():
        v_list = subprocess.run([str(vik_bin), "user", "list"], capture_output=True, text=True, check=False)
        for line in (v_list.stdout or "").splitlines():
            if "│" in line:
                cols = [c.strip() for c in line.split("│") if c.strip()]
                if len(cols) >= 2 and cols[0].isdigit() and cols[0] != "1" and cols[1].lower() == username.lower():
                    v_del = subprocess.run([str(vik_bin), "user", "delete", cols[0], "-n", "-c"], capture_output=True, text=True, check=False)
                    detail["vikunja_deleted"] = {"uid": cols[0], "rc": v_del.returncode}
                    break
    return detail


def reclaim_account(store: hub.HubAccountsStore, username: str, run: bool = False, env: dict[str, str] | None = None) -> tuple[int, dict]:
    env = env or {}
    clean_user = (username or "").strip()
    if not clean_user or not hub.VALID_USERNAME_RE.match(clean_user):
        return 1, {"ok": False, "error": "invalid_username"}
    if clean_user == "LiuKoushui":
        return 1, {"ok": False, "error": "cannot_delete_main_account"}
    if not store.has_account(clean_user):
        return 1, {"ok": False, "error": "account_not_found"}

    plan = [
        f"docker stop vanblog-{clean_user}",
        f"docker rm vanblog-{clean_user}",
        f"docker volume rm vanblog-{clean_user}-static",
        f"删除 DNS {clean_user}.example.com",
        "备份归档并进入保留期清理队列",
    ]
    detail: dict = {}
    deleted = False
    if run:
        detail = _cleanup_runtime_artifacts(clean_user, env)
        try:
            import apply_handler
            memos_base = env.get("HUB_ACCOUNTS_MEMOS_BASE_URL", "http://127.0.0.1:5230").rstrip("/")
            memos_admin = env.get("MEMOS_ADMIN_TOKEN", "") or apply_handler._read_store_admin_token(store, "memos")
            if memos_admin and clean_user.lower() != "liukoushui":
                req = urllib.request.Request(
                    f"{memos_base}/api/v1/users/{urllib.parse.quote(clean_user)}",
                    method="DELETE",
                    headers={"Authorization": f"Bearer {memos_admin}"},
                )
                with urllib.request.urlopen(req, timeout=8) as r:
                    detail["memos_deleted"] = r.status
        except Exception as e:  # noqa: BLE001
            detail["memos_deleted"] = str(e)[:120]
        deleted = store.delete_account(clean_user)
    return 0, {
        "ok": True,
        "username": clean_user,
        "run": run,
        "deleted": deleted,
        "plan": plan,
        "detail": detail,
    }


def _daemon_delete(username: str, run: bool, env: dict[str, str]) -> tuple[int, dict] | None:
    base = env.get("HUB_ACCOUNTS_LOCAL_URL", "http://127.0.0.1:8787").rstrip("/")
    admin_tok = env.get("HUB_ACCOUNTS_ADMIN_TOKEN", "")
    signing = env.get("HUB_ACCOUNTS_SIGNING_SECRET", "")
    if not admin_tok:
        return None
    try:
        with urllib.request.urlopen(f"{base}/api/hub-accounts/health", timeout=1.5) as r:
            if r.status != 200:
                return None
    except Exception:
        return None
    raw = json.dumps({"username": username, "reclaim": run}, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
    hdrs = {"Authorization": f"Bearer {admin_tok}", "Content-Type": "application/json"}
    if signing:
        hdrs["X-Hub-Signature"] = hmac.new(signing.encode(), raw, hashlib.sha256).hexdigest()
    req = urllib.request.Request(f"{base}/api/hub-accounts/admin/account/delete", data=raw, method="POST", headers=hdrs)
    try:
        with urllib.request.urlopen(req, timeout=90) as r:
            data = json.loads(r.read().decode("utf-8") or "{}")
            return (0 if data.get("ok") else 1), data
    except urllib.error.HTTPError as e:
        return 1, json.loads(e.read().decode("utf-8", "replace") or '{"ok":false}')


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("username")
    ap.add_argument("--run", action="store_true")
    a = ap.parse_args()
    env = _load_env()
    if a.run:
        via_daemon = _daemon_delete(a.username, True, env)
        if via_daemon is not None:
            code, out = via_daemon
            print(json.dumps(out, ensure_ascii=False, indent=2))
            return code
    s = _store(env)
    code, out = reclaim_account(s, a.username, run=a.run, env=env)
    print(json.dumps(out, ensure_ascii=False, indent=2))
    return code


if __name__ == "__main__":
    raise SystemExit(main())
