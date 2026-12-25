#!/usr/bin/env python3
"""Cloudflare DNS helper for tenant subdomains (2.4.3).

Token / zone stored in /etc/hub-accounts/hub-accounts.env (600), never in repo.
Usage:
  python3 cloudflare_dns.py ensure-a <prefix> [--ip 203.0.113.10]
  python3 cloudflare_dns.py ensure-txt <name> <value>
  python3 cloudflare_dns.py list <name>
"""
from __future__ import annotations
import argparse, json, os, re, sys, urllib.parse, urllib.request, urllib.error

BASE = "https://api.cloudflare.com/client/v4"
DEFAULT_IP = "203.0.113.10"
_DOMAIN_RE = re.compile(r"^(?=.{1,253}$)(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z0-9][a-z0-9-]{0,61}[a-z0-9]$")


def is_valid_domain(domain: str) -> bool:
    d = (domain or "").strip().lower().rstrip(".")
    return bool(_DOMAIN_RE.match(d))


def is_allowed_cname_target(target: str) -> bool:
    a = (target or "").strip().lower().rstrip(".")
    return a == "example.com" or a.endswith(".example.com")


def _env() -> dict:
    p = os.environ.get("HUB_ACCOUNTS_ENV_FILE", "/etc/hub-accounts/hub-accounts.env")
    env: dict[str, str] = {}
    if os.path.exists(p):
        with open(p, encoding="utf-8") as fh:
            for line in fh:
                s = line.strip()
                if not s or s.startswith("#") or "=" not in s:
                    continue
                k, v = s.split("=", 1)
                clean_v = v.strip()
                if len(clean_v) >= 2 and clean_v[0] == clean_v[-1] and clean_v[0] in ('"', "'"):
                    clean_v = clean_v[1:-1]
                env[k.strip()] = clean_v
    for k, v in os.environ.items():
        clean_v = v.strip()
        if len(clean_v) >= 2 and clean_v[0] == clean_v[-1] and clean_v[0] in ('"', "'"):
            clean_v = clean_v[1:-1]
        env[k] = clean_v
    return env


def _call(method: str, url: str, token: str, data=None) -> dict:
    req = urllib.request.Request(url, data=json.dumps(data).encode() if data else None, method=method,
                                 headers={"Authorization": "Bearer " + token, "Content-Type": "application/json"})
    try:
        with urllib.request.urlopen(req, timeout=20) as resp:
            return json.loads(resp.read())
    except urllib.error.HTTPError as e:
        return {"success": False, "http": e.code, "body": e.read().decode("utf-8", "replace")[:200]}
    except Exception as e:  # noqa: BLE001
        return {"success": False, "error": str(e)[:200]}


def verify_custom_domain(domain: str) -> dict:
    """2.4.2：用 Google DNS-over-HTTPS 查 CNAME 是否指向 example.com。"""
    import urllib.parse
    d_clean = (domain or "").strip().lower().rstrip(".")
    if not is_valid_domain(d_clean):
        return {"ok": False, "error": "invalid_domain"}
    url = "https://dns.google/resolve?name=" + urllib.parse.quote(d_clean) + "&type=CNAME"
    try:
        with urllib.request.urlopen(url, timeout=20) as resp:
            d = json.loads(resp.read())
        answers = [a.get("data", "").rstrip(".") for a in d.get("Answer", [])]
        return {"ok": any(is_allowed_cname_target(a) for a in answers), "answers": answers}
    except Exception as e:  # noqa: BLE001
        return {"ok": False, "error": str(e)}


def delete_record(name: str, etype: str = "A") -> dict:
    if not is_valid_domain(name):
        return {"ok": False, "error": "invalid_domain"}
    env = _env(); token = env["CLOUDFLARE_API_TOKEN"]; zone = env["CLOUDFLARE_ZONE_ID"]
    url = f"{BASE}/zones/{urllib.parse.quote(zone)}/dns_records"
    qs = urllib.parse.urlencode({"type": etype, "name": name})
    got = _call("GET", f"{url}?{qs}", token)
    if not got.get("success"):
        return {"ok": False, "error": got.get("error") or got.get("body") or "list_failed"}
    ids = [r["id"] for r in got.get("result", [])]
    failed = []
    for i in ids:
        dr = _call("DELETE", f"{url}/{urllib.parse.quote(str(i))}", token)
        if not dr.get("success"):
            failed.append(i)
    return {"ok": not failed, "deleted": len(ids) - len(failed), "failed": failed}


def ensure_record(etype: str, name: str, content: str) -> dict:
    if not is_valid_domain(name):
        return {"ok": False, "error": "invalid_domain"}
    env = _env(); token = env["CLOUDFLARE_API_TOKEN"]; zone = env["CLOUDFLARE_ZONE_ID"]
    url = f"{BASE}/zones/{urllib.parse.quote(zone)}/dns_records"
    qs = urllib.parse.urlencode({"type": etype, "name": name})
    got = _call("GET", f"{url}?{qs}", token)
    if got.get("success") and got.get("result"):
        return {"ok": True, "action": "exists", "id": got["result"][0]["id"]}
    r = _call("POST", url, token, {"type": etype, "name": name, "content": content, "ttl": 1})
    return {"ok": bool(r.get("success")), "action": "create", "id": (r.get("result") or {}).get("id"), "errors": r.get("errors")}


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("action", choices=["ensure-a", "ensure-txt", "list", "verify-cname", "delete-a"])
    ap.add_argument("name")
    ap.add_argument("value", nargs="?")
    ap.add_argument("--ip", default=DEFAULT_IP)
    a = ap.parse_args()
    if a.action == "ensure-a":
        print(ensure_record("A", f"{a.name}.example.com", a.ip))
    elif a.action == "ensure-txt":
        print(ensure_record("TXT", a.name, a.value or ""))
    elif a.action == "verify-cname":
        print(verify_custom_domain(a.name))
    elif a.action == "delete-a":
        print(delete_record(f"{a.name}.example.com"))
    else:
        env = _env()
        qs = urllib.parse.urlencode({"name": a.name})
        url = f"{BASE}/zones/{urllib.parse.quote(env['CLOUDFLARE_ZONE_ID'])}/dns_records?{qs}"
        print(_call("GET", url, env["CLOUDFLARE_API_TOKEN"]))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
