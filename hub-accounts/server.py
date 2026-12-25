#!/usr/bin/env python3
"""hub-accounts 主账号服务端绑定参考实现（第一期）。

纯标准库：JSON 文件存储 + HMAC-SHA256 keystream 加密 + PBKDF2 密码 verifier + 登录锁定审计。
生产部署：独立容器/Magpie 模块，TLS 由 OpenResty 终结，密钥由环境变量注入。
"""
from __future__ import annotations

import argparse
import base64
import hashlib
import hmac
import html as _html
import json
import os
import re
import secrets
import tempfile
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
from http.server import BaseHTTPRequestHandler, HTTPServer, ThreadingHTTPServer
from pathlib import Path

# 2026-12-18 规划 A2：GitHub/Obsidian 绑定下线；登录也不再下发任何服务 token。
SERVICES = ("vikunja", "memos", "vanblog", "ai_gateway")
LEGACY_SERVICES = ("github",)
PBKDF2_ITERATIONS = 120_000
MAX_FAILED_ATTEMPTS = 5
LOCKOUT_SECONDS = 300

EMAIL_CODE_TTL_SECONDS = 600
EMAIL_CODE_COOLDOWN_SECONDS = 60
EMAIL_CODE_MAX_ATTEMPTS = 5
SESSION_TTL_SECONDS = 30 * 86400
APPLY_STATUSES = ("pending", "approved", "rejected")
VALID_USERNAME_RE = re.compile(r"^[A-Za-z0-9_-]{1,32}$")
ADMIN_USERNAME = os.environ.get("HUB_ACCOUNTS_ADMIN_USER", "LiuKoushui").strip() or "LiuKoushui"
MAX_REQUEST_BODY_BYTES = 2 * 1024 * 1024
VERIFIED_EMAIL_TTL_SECONDS = 1800
VALID_ICON_PATH_RE = re.compile(r"^$|^/api/hub-accounts/icons/[a-f0-9]{16,32}\.(png|jpg|webp)$")
VALID_COLOR_RE = re.compile(r"^$|^#[0-9a-fA-F]{3,8}$")
MAX_AUDIT_ENTRIES = 2000


def load_env_file(env_path: str | Path | None = None) -> dict[str, str]:
    """Unified env loader: process environment takes precedence over env file."""
    path = Path(env_path or os.environ.get("HUB_ACCOUNTS_ENV_FILE", "/etc/hub-accounts/hub-accounts.env"))
    env: dict[str, str] = {}
    if path.exists():
        for line in path.read_text(encoding="utf-8").splitlines():
            stripped = line.strip()
            if not stripped or stripped.startswith("#") or "=" not in stripped:
                continue
            k, v = stripped.split("=", 1)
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


def _safe_compare_digest(a: str, b: str) -> bool:
    if not isinstance(a, str) or not isinstance(b, str):
        return False
    return hmac.compare_digest(a.encode("utf-8", errors="ignore"), b.encode("utf-8", errors="ignore"))
MOBILE_ADMIN_PATHS = frozenset({
    "/api/hub-accounts/admin/applications",
    "/api/hub-accounts/admin/review",
    "/api/hub-accounts/admin/accounts",
    "/api/hub-accounts/admin/account/delete",
    "/api/hub-accounts/admin/provision/job",
})
DELEGATED_MAIN_TODO_PREFIX = "hubmt_"


def is_jwt_expired(token: str, now_ts: float | None = None, leeway_seconds: int = 30) -> bool:
    """判断 JWT 是否已过期（含 leeway）。非 JWT 或缺少数值 exp 时返回 False。"""
    parts = (token or "").strip().split(".")
    if len(parts) != 3:
        return False
    try:
        seg = parts[1]
        padded = seg + "=" * (-len(seg) % 4)
        payload = json.loads(base64.urlsafe_b64decode(padded.encode("ascii")).decode("utf-8"))
        if not isinstance(payload, dict):
            return False
        exp = payload.get("exp")
        if not isinstance(exp, (int, float)) or isinstance(exp, bool):
            return False
        ref_now = time.time() if now_ts is None else float(now_ts)
        return float(exp) <= ref_now + leeway_seconds
    except Exception:
        return False


def validate_password_policy(password: str) -> str | None:
    """统一密码策略校验（8–128 字符，非纯空白）。合规返回 None，否则返回错误码。"""
    if not isinstance(password, str) or not password.strip():
        return "password must be 8-128 characters"
    if len(password) < 8 or len(password) > 128:
        return "password must be 8-128 characters"
    return None


def canonical_username_key(username: str) -> str:
    return re.sub(r"[^a-z0-9_-]", "", (username or "").strip().lower())


def normalize_email(email: str) -> str:
    return (email or "").strip().lower()


def valid_email(email: str) -> bool:
    e = normalize_email(email)
    return "@" in e and "." in e.split("@")[-1] and len(e) <= 254 and " " not in e


def hash_email_code(code: str, email: str, secret: bytes) -> str:
    return hmac.new(secret, (normalize_email(email) + ":" + str(code or "")).encode("utf-8"), hashlib.sha256).hexdigest()


class SlidingWindowRateLimiter:
    """按来源 IP 的滑动窗口限流（登录接口默认 30 次/分钟）。"""

    def __init__(self, max_events: int = 30, window_seconds: float = 60.0, now=time.monotonic):
        self.max_events = max_events
        self.window_seconds = window_seconds
        self.now = now
        self._hits: dict[str, list[float]] = {}
        self._lock = threading.Lock()
        self._ops = 0

    def allow(self, key: str) -> bool:
        with self._lock:
            now_ts = self.now()
            cutoff = now_ts - self.window_seconds
            self._ops += 1
            if self._ops % 256 == 0 or len(self._hits) > 4096:
                stale = [k for k, v in self._hits.items() if not v or v[-1] < cutoff]
                for k in stale:
                    self._hits.pop(k, None)
            hits = [t for t in self._hits.get(key, []) if t >= cutoff]
            if len(hits) >= self.max_events:
                self._hits[key] = hits
                return False
            hits.append(now_ts)
            self._hits[key] = hits
            return True


def _b64(raw: bytes) -> str:
    return base64.b64encode(raw).decode("ascii")


def _unb64(text: str) -> bytes:
    return base64.b64decode(text)


def _derive(key: bytes, label: bytes) -> bytes:
    return hmac.new(key, label, hashlib.sha256).digest()


def _keystream(key: bytes, nonce: bytes, size: int) -> bytes:
    out = bytearray()
    counter = 0
    while len(out) < size:
        out.extend(hmac.new(key, nonce + counter.to_bytes(4, "big"), hashlib.sha256).digest())
        counter += 1
    return bytes(out[:size])


def seal(plaintext: str, master_key: bytes) -> dict:
    """AEAD-like：nonce + HMAC-SHA256 keystream 加密 + HMAC-SHA256 tag。"""
    raw = plaintext.encode("utf-8")
    nonce = secrets.token_bytes(16)
    enc_key = _derive(master_key, b"hub-accounts/enc")
    mac_key = _derive(master_key, b"hub-accounts/mac")
    ciphertext = bytes(a ^ b for a, b in zip(raw, _keystream(enc_key, nonce, len(raw))))
    tag = hmac.new(mac_key, nonce + ciphertext, hashlib.sha256).digest()
    return {"v": 1, "n": _b64(nonce), "c": _b64(ciphertext), "t": _b64(tag)}


def open_sealed(envelope: dict, master_key: bytes) -> str:
    nonce = _unb64(envelope["n"])
    ciphertext = _unb64(envelope["c"])
    mac_key = _derive(master_key, b"hub-accounts/mac")
    expected = hmac.new(mac_key, nonce + ciphertext, hashlib.sha256).digest()
    if not hmac.compare_digest(expected, _unb64(envelope["t"])):
        raise ValueError("token ciphertext tag mismatch")
    enc_key = _derive(master_key, b"hub-accounts/enc")
    return bytes(a ^ b for a, b in zip(ciphertext, _keystream(enc_key, nonce, len(ciphertext)))).decode("utf-8")


def hash_password(password: str, salt: bytes | None = None) -> tuple[str, str]:
    salt = salt or secrets.token_bytes(16)
    digest = hashlib.pbkdf2_hmac("sha256", password.encode("utf-8"), salt, PBKDF2_ITERATIONS)
    return _b64(salt), _b64(digest)


def verify_password(password: str, salt_b64: str, hash_b64: str) -> bool:
    digest = hashlib.pbkdf2_hmac("sha256", password.encode("utf-8"), _unb64(salt_b64), PBKDF2_ITERATIONS)
    return hmac.compare_digest(_b64(digest), hash_b64)


class HubAccountsStore:
    """账号库 + 绑定 + 审计（JSON 文件，线程锁内读改写）。"""

    def __init__(self, path: str | Path, master_key: bytes, now=time.time):
        self.path = Path(path)
        self.master_key = master_key
        self.now = now
        self._lock = threading.RLock()
        self._data = self._load()
        self._purge_legacy_bindings()

    def _purge_legacy_bindings(self) -> None:
        """A1：token 信封绑定下线 —— 存量 bindings 先迁移到内部 serviceCredentials 再清理。

        旧数据里的 vikunja/vanblog 等 sealed 凭据是服务端内部要用的（主库同令牌 / 租户 token），
        不能直接丢；统一转 serviceCredentials（不随登录下发），随后删掉 bindings 信封。
        """
        changed = False
        for acc in (self._data.get("accounts") or {}).values():
            if not isinstance(acc, dict) or "bindings" not in acc:
                continue
            old = acc.pop("bindings", None) or {}
            if isinstance(old, dict):
                creds = acc.setdefault("serviceCredentials", {})
                for service, entry in old.items():
                    if service not in SERVICES or not isinstance(entry, dict):
                        continue
                    if entry.get("revoked") or "sealed" not in entry:
                        continue
                    creds.setdefault(service, {"sealed": entry["sealed"], "updatedAt": int(self.now())})
            changed = True
        if changed:
            self._save()

    SOCIAL_DATA_KEYS = ("groups", "group_members", "group_messages", "group_reads")
    # 2026-12-18 拍板：不做共享 —— 共享邀请/日记逐条授权/博客草稿协作数据清理
    SHARE_DATA_KEYS = ("share_invites", "diary_grants", "blog_drafts")

    def _load(self) -> dict:
        if self.path.exists():
            data = json.loads(self.path.read_text(encoding="utf-8"))
            # E17 砍社交：群聊/私信/联系人数据清理（保留共享邀请/日记授权/草稿协作）
            for key in self.SOCIAL_DATA_KEYS + self.SHARE_DATA_KEYS:
                data.pop(key, None)
            return data
        return {"accounts": {}, "audit": []}

    def _save(self) -> None:
        with self._lock:
            self.path.parent.mkdir(parents=True, exist_ok=True)
            payload = json.dumps(self._data, ensure_ascii=False, indent=2)
            fd, tmp_name = tempfile.mkstemp(
                prefix=f".{self.path.name}.",
                suffix=".tmp",
                dir=str(self.path.parent),
            )
            try:
                with os.fdopen(fd, "w", encoding="utf-8") as f:
                    f.write(payload)
                    f.flush()
                    os.fsync(f.fileno())
                os.replace(tmp_name, self.path)
            except BaseException:
                if os.path.exists(tmp_name):
                    try:
                        os.unlink(tmp_name)
                    except OSError:
                        pass
                raise

    def has_account(self, username: str) -> bool:
        with self._lock:
            return (username or "").strip() in self._data.get("accounts", {})

    def has_account_ci(self, username: str) -> bool:
        target = canonical_username_key(username)
        if not target:
            return False
        with self._lock:
            return any(canonical_username_key(k) == target for k in self._data.get("accounts", {}))

    def _find_username_collision_locked(self, username: str, ignore_email: str | None = None) -> str | None:
        target_key = canonical_username_key(username)
        if not target_key:
            return ""
        for existing in self._data.get("accounts", {}):
            if canonical_username_key(existing) == target_key:
                return existing
        for app in self._data.get("applications", {}).values():
            if ignore_email and app.get("email") == ignore_email:
                continue
            if app.get("status") in ("pending", "approved") and canonical_username_key(app.get("username", "")) == target_key:
                return app.get("username", "")
        return None

    def _session_key(self) -> bytes:
        return _derive(self.master_key, b"hub-accounts/session")

    def issue_session_token(self, username: str, ttl_seconds: int = SESSION_TTL_SECONDS) -> str:
        with self._lock:
            acc = self._data.get("accounts", {}).get(username)
            if not acc:
                return ""
            payload = {
                "u": username,
                "e": int(acc.get("sessionEpoch", 0)),
                "exp": int(self.now() + ttl_seconds),
                "n": secrets.token_hex(8),
            }
            raw = base64.urlsafe_b64encode(
                json.dumps(payload, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
            ).decode("ascii").rstrip("=")
            sig = hmac.new(self._session_key(), raw.encode("ascii"), hashlib.sha256).hexdigest()
            return f"{raw}.{sig}"

    def authenticate_session(self, token: str) -> str | None:
        if not token or "." not in token:
            return None
        raw, sig = token.split(".", 1)
        expected = hmac.new(self._session_key(), raw.encode("ascii"), hashlib.sha256).hexdigest()
        if not _safe_compare_digest(expected, sig):
            return None
        try:
            padded = raw + "=" * (-len(raw) % 4)
            payload = json.loads(base64.urlsafe_b64decode(padded.encode("ascii")).decode("utf-8"))
        except Exception:
            return None
        username = payload.get("u")
        if not isinstance(username, str) or not username:
            return None
        if int(payload.get("exp", 0)) < self.now():
            return None
        with self._lock:
            acc = self._data.get("accounts", {}).get(username)
            if not acc:
                return None
            if int(acc.get("sessionEpoch", 0)) != int(payload.get("e", -1)):
                return None
            return username

    def provision_account(self, username: str, password: str, tokens: dict[str, str], account_type: str = "admin") -> None:
        clean = (username or "").strip()
        if not VALID_USERNAME_RE.match(clean) or clean.startswith("-"):
            raise ValueError("invalid_username")
        acct_type = account_type if account_type in ("admin", "friend") else "friend"
        with self._lock:
            collision = self._find_username_collision_locked(clean)
            if collision is not None and collision != clean:
                raise ValueError("username_collision")
            salt_b64, hash_b64 = hash_password(password)
            self._data["accounts"][clean] = {
                "username": clean,
                "accountType": acct_type,
                "passwordSalt": salt_b64,
                "passwordHash": hash_b64,
                "failedAttempts": 0,
                "lockoutUntilEpoch": 0,
                "sessionEpoch": 0,
                # A1：服务端不再保存"绑定信封"；仅保留服务端内部开通流程需要的凭据（AI key / 租户 token）
                "serviceCredentials": {
                    s: self._seal_credential(tokens.get(s, "")) for s in SERVICES if tokens.get(s)
                },
                "createdAt": int(self.now()),
            }
            self._audit("provision", clean, {"services": list(SERVICES), "accountType": acct_type})
            self._save()

    def _seal_credential(self, token: str) -> dict:
        return {"sealed": seal(token, self.master_key), "updatedAt": int(self.now())}

    def set_service_credential(self, username: str, service: str, token: str) -> bool:
        """服务端内部凭据（不随登录下发、不提供 HTTP 吊销/续期管理接口）。"""
        with self._lock:
            acc = self._data["accounts"].get(username)
            if not acc or service not in SERVICES:
                return False
            acc.setdefault("serviceCredentials", {})[service] = self._seal_credential(token)
            self._save()
            return True

    def get_service_credential(self, username: str, service: str) -> str:
        with self._lock:
            acc = self._data.get("accounts", {}).get(username) or {}
            b = (acc.get("serviceCredentials") or {}).get(service)
            if not b:
                return ""
            return open_sealed(b["sealed"], self.master_key)

    def login(self, username: str, password: str) -> dict:
        with self._lock:
            acc = self._data["accounts"].get(username)
            if not acc:
                self._audit("login_failed", username, {"reason": "no_account"})
                self._save()
                return {"ok": False, "error": "invalid credentials"}
            if acc["lockoutUntilEpoch"] > self.now():
                return {"ok": False, "error": "locked", "lockoutRemainingSeconds": int(acc["lockoutUntilEpoch"] - self.now())}
            if not verify_password(password, acc["passwordSalt"], acc["passwordHash"]):
                acc["failedAttempts"] += 1
                if acc["failedAttempts"] >= MAX_FAILED_ATTEMPTS:
                    acc["lockoutUntilEpoch"] = int(self.now() + LOCKOUT_SECONDS)
                    acc["failedAttempts"] = 0
                self._audit("login_failed", username, {"failedAttempts": acc["failedAttempts"]})
                self._save()
                return {"ok": False, "error": "invalid credentials"}
            acc["failedAttempts"] = 0
            session_token = self.issue_session_token(username)
            epoch = int(acc.get("sessionEpoch", 0))
            is_admin = acc.get("accountType", "admin" if username == ADMIN_USERNAME else "friend") == "admin"
            is_friend = not is_admin
            self._audit("login_ok", username, {})
            self._save()
            result = {
                "ok": True,
                "username": username,
                "accountType": "friend" if is_friend else "admin",
                "sessionToken": session_token,
                "sessionEpoch": epoch,
                "brandConfig": self.brand_config_for(username),
                "features": self.features_for(username),
            }
            # 2026-12-18 用户反馈：之前新账号登录后日记直接是登录态 → 登录仅回传「日记」一个板块令牌（自动登录日记）
            memos_token = self.get_service_credential(username, "memos")
            if memos_token:
                result["memosToken"] = memos_token
            vanblog_token = self.get_service_credential(username, "vanblog")
            if vanblog_token:
                if is_jwt_expired(vanblog_token, now_ts=self.now()):
                    self._audit("vanblog_token_expired", username, {})
                    self._save()
                else:
                    result["vanblogToken"] = vanblog_token
            # 用户反馈：之前新账号登录后博客/日记都是直接登录态 → 登录回传这两个板块凭据（其余板块仍板块内登录）
            return result

    def change_password(self, username: str, old_password: str, new_password: str) -> dict:
        """C2.4：改主密码后旧密码失效，绑定 token 保留（下次登录自动按新密码重新绑定）。"""
        pw_err = validate_password_policy(new_password)
        if pw_err:
            return {"ok": False, "error": pw_err}
        with self._lock:
            acc = self._data["accounts"].get(username)
            if not acc or not verify_password(old_password, acc["passwordSalt"], acc["passwordHash"]):
                self._audit("change_password_failed", username, {})
                self._save()
                return {"ok": False, "error": "invalid credentials"}
            salt_b64, hash_b64 = hash_password(new_password)
            acc["passwordSalt"] = salt_b64
            acc["passwordHash"] = hash_b64
            acc["failedAttempts"] = 0
            acc["sessionEpoch"] = int(acc.get("sessionEpoch", 0)) + 1
            self._audit("change_password", username, {})
            self._save()
            return {"ok": True}

    @staticmethod
    def _email_code_key(email: str, purpose: str) -> str:
        return f"{normalize_email(email)}::{purpose}"

    def request_email_code(self, email: str, purpose: str = "apply", enforce_cooldown: bool = True) -> str:
        """生成邮箱验证码（6 位数字），哈希后按 (email, purpose) 隔离存服务端。"""
        mail = normalize_email(email)
        key = self._email_code_key(mail, purpose)
        with self._lock:
            codes = self._data.setdefault("email_codes", {})
            prev = codes.get(key) or (codes.get(mail) if (codes.get(mail) or {}).get("purpose") == purpose else None)
            if enforce_cooldown and prev and (int(prev.get("createdAt", 0)) + EMAIL_CODE_COOLDOWN_SECONDS) > self.now():
                raise ValueError("cooldown")
            code = f"{secrets.randbelow(10**6):06d}"
            codes[key] = {
                "purpose": purpose,
                "hash": hash_email_code(code, mail, self.master_key),
                "expiresAt": int(self.now() + EMAIL_CODE_TTL_SECONDS),
                "attempts": 0,
                "createdAt": int(self.now()),
            }
            self._audit("email_code_request", mail, {"purpose": purpose})
            self._save()
            return code

    def verify_email_code(self, email: str, code: str, expected_purpose: str | None = None) -> bool:
        if not isinstance(code, str) or not code.strip():
            return False
        mail = normalize_email(email)
        with self._lock:
            codes = self._data.get("email_codes", {})
            key = self._email_code_key(mail, expected_purpose) if expected_purpose else None
            rec = codes.get(key) if key else None
            used_key = key if rec is not None else mail
            if rec is None and expected_purpose is None:
                for candidate_key in (f"{mail}::apply", f"{mail}::reset"):
                    if candidate_key in codes:
                        rec = codes[candidate_key]
                        used_key = candidate_key
                        break
            if rec is None:
                rec = codes.get(mail)
            if not rec or rec.get("expiresAt", 0) < self.now():
                return False
            rec["attempts"] = rec.get("attempts", 0) + 1
            if rec["attempts"] > EMAIL_CODE_MAX_ATTEMPTS:
                self._save()
                return False
            rec_purpose = rec.get("purpose", "apply")
            if expected_purpose is not None and rec_purpose != expected_purpose:
                self._audit("email_code_verify", mail, {"ok": False, "reason": "purpose_mismatch"})
                self._save()
                return False
            ok = _safe_compare_digest(rec.get("hash", ""), hash_email_code(code, mail, self.master_key))
            if ok:
                self._data.setdefault("verified_emails", {})[mail] = {
                    "verifiedAt": int(self.now()),
                    "purpose": rec_purpose,
                }
                codes.pop(used_key, None)
            self._audit("email_code_verify", mail, {"ok": ok, "purpose": rec_purpose})
            self._save()
            return ok

    def is_email_verified(self, email: str, required_purpose: str = "apply") -> bool:
        mail = normalize_email(email)
        with self._lock:
            entry = self._data.get("verified_emails", {}).get(mail)
            if entry is None:
                return False
            if isinstance(entry, dict):
                if entry.get("purpose") != required_purpose:
                    return False
                verified_at = int(entry.get("verifiedAt", 0) or 0)
                if verified_at and (verified_at + VERIFIED_EMAIL_TTL_SECONDS) < self.now():
                    return False
                return True
            return required_purpose == "apply"

    def submit_application(self, username: str, email: str, app_name: str, color: str, icon_path: str = "", purpose: str = "", password: str = "") -> dict:
        """第二期：朋友申请（需先通过邮箱验证）。禁止覆盖已 approved 的申请，拦截保留子域名。"""
        mail = normalize_email(email)
        pw = str(password or "")
        if pw:
            pw_err = validate_password_policy(pw)
            if pw_err:
                return {"ok": False, "error": pw_err}
        clean_color = str(color or "").strip()[:16]
        if not VALID_COLOR_RE.match(clean_color):
            return {"ok": False, "error": "invalid color"}
        clean_icon = str(icon_path or "").strip()
        if not VALID_ICON_PATH_RE.match(clean_icon):
            return {"ok": False, "error": "invalid iconPath"}
        with self._lock:
            if not self.is_email_verified(mail, required_purpose="apply"):
                return {"ok": False, "error": "email not verified"}
            user = (username or "").strip()
            if not VALID_USERNAME_RE.match(user) or user.startswith("-") or user.endswith("-"):
                return {"ok": False, "error": "invalid username"}
            normalized_sub = user.lower().replace("_", "-")
            if user.lower() in self.RESERVED_SUBDOMAINS or normalized_sub in self.RESERVED_SUBDOMAINS:
                return {"ok": False, "error": "reserved_prefix"}
            apps = self._data.setdefault("applications", {})
            existing_app = apps.get(mail)
            if isinstance(existing_app, dict) and existing_app.get("status") == "approved":
                return {"ok": False, "error": "already_approved"}
            collision = self._find_username_collision_locked(user, ignore_email=mail)
            if collision is not None:
                return {"ok": False, "error": "username exists"}
            entry = {
                "username": user, "email": mail, "appName": (app_name or "").strip()[:40] or user,
                "color": clean_color, "iconPath": clean_icon,
                "purpose": (purpose or "").strip()[:200],
                "status": "pending", "submittedAt": int(self.now()),
            }
            if pw:
                entry["sealedPassword"] = seal(pw, self.master_key)
            apps[mail] = entry
            self._data.get("verified_emails", {}).pop(mail, None)
            self._audit("application_submit", user, {"email": mail, "hasPassword": bool(pw)})
            self._save()
            return {"ok": True, "status": "pending"}

    def review_application(self, email: str, decision: str, review_note: str = "") -> dict:
        mail = normalize_email(email)
        with self._lock:
            apps = self._data.get("applications", {})
            app = apps.get(mail)
            if not app:
                return {"ok": False, "error": "application not found"}
            if decision not in ("approved", "rejected"):
                return {"ok": False, "error": "invalid decision"}
            app["status"] = decision
            app["reviewedAt"] = int(self.now())
            app["reviewNote"] = review_note[:200]
            self._audit("application_" + decision, app.get("username", ""), {"email": mail})
            self._save()
            return {"ok": True, "status": decision}

    def list_applications(self, status: str | None = None) -> list:
        with self._lock:
            items = list(self._data.get("applications", {}).values())
            if status:
                items = [a for a in items if a.get("status") == status]
            out = []
            for a in sorted(items, key=lambda item: item.get("submittedAt", 0), reverse=True):
                row = {k: v for k, v in a.items() if k != "sealedPassword"}
                row["hasPassword"] = bool(a.get("sealedPassword"))
                out.append(row)
            return out

    def peek_application_password(self, email: str) -> str | None:
        mail = normalize_email(email)
        with self._lock:
            app = self._data.get("applications", {}).get(mail) or {}
            env = app.get("sealedPassword")
            if not env:
                return None
            return open_sealed(env, self.master_key)

    def clear_application_password(self, email: str) -> None:
        mail = normalize_email(email)
        with self._lock:
            app = self._data.get("applications", {}).get(mail)
            if app and "sealedPassword" in app:
                app.pop("sealedPassword", None)
                self._save()

    # ---------- C10：审批后异步开通任务（每步状态落盘，失败可重试） ----------

    def create_provision_job(self, email: str) -> dict:
        mail = normalize_email(email)
        with self._lock:
            app = self._data.get("applications", {}).get(mail)
            if not app:
                return {"ok": False, "error": "application not found"}
            jobs = self._data.setdefault("provision_jobs", {})
            # 同一申请已有排队/运行中的任务时复用，避免重复点击触发并发开通
            for job in jobs.values():
                if job.get("email") == mail and job.get("status") in ("queued", "running"):
                    return {"ok": True, "jobId": job["id"], "reused": True}
            job_id = f"job_{secrets.token_hex(6)}"
            now = int(self.now())
            jobs[job_id] = {
                "id": job_id,
                "email": mail,
                "username": app.get("username", ""),
                "status": "queued",
                "steps": [],
                "error": "",
                "createdAt": now,
                "updatedAt": now,
            }
            self._audit("provision_queued", app.get("username", ""), {"email": mail, "jobId": job_id})
            self._save()
            return {"ok": True, "jobId": job_id}

    def update_provision_job(self, job_id: str, **fields) -> bool:
        with self._lock:
            job = self._data.get("provision_jobs", {}).get(job_id)
            if not job:
                return False
            job.update(fields)
            job["updatedAt"] = int(self.now())
            self._save()
            return True

    def set_provision_step(self, job_id: str, step: str, status: str, detail: str = "") -> None:
        with self._lock:
            job = self._data.get("provision_jobs", {}).get(job_id)
            if not job:
                return
            steps = job.setdefault("steps", [])
            existing = next((s for s in steps if s.get("step") == step), None)
            now = int(self.now())
            if existing is None:
                steps.append({"step": step, "status": status, "detail": detail[:300], "updatedAt": now})
            else:
                existing.update({"status": status, "detail": detail[:300], "updatedAt": now})
            job["updatedAt"] = now
            self._save()

    def requeue_failed_provision_job(self, job_id: str) -> dict | None:
        with self._lock:
            job = self._data.get("provision_jobs", {}).get(job_id)
            if not job or job.get("status") != "failed":
                return None
            job["status"] = "queued"
            job["error"] = ""
            job["steps"] = []
            job["updatedAt"] = int(self.now())
            self._save()
            return json.loads(json.dumps(job))

    def mark_stale_provision_jobs_failed(self) -> int:
        with self._lock:
            count = 0
            now = int(self.now())
            for job in self._data.get("provision_jobs", {}).values():
                if job.get("status") in ("queued", "running"):
                    job["status"] = "failed"
                    job["error"] = "interrupted_by_restart"
                    job["updatedAt"] = now
                    count += 1
            if count:
                self._save()
            return count

    def get_provision_job(self, job_id: str) -> dict | None:
        with self._lock:
            job = self._data.get("provision_jobs", {}).get(job_id)
            return json.loads(json.dumps(job)) if job else None

    def list_provision_jobs(self, email: str = "") -> list:
        with self._lock:
            items = list(self._data.get("provision_jobs", {}).values())
            if email:
                mail = normalize_email(email)
                items = [j for j in items if j.get("email") == mail]
            return sorted(items, key=lambda j: j.get("createdAt", 0), reverse=True)

    def brand_config_for(self, username: str) -> dict:
        """第二期：登录时随 token 下发 brand_config（未配置返回默认空配置）。"""
        with self._lock:
            acc = self._data.get("accounts", {}).get(username) or {}
            cfg = acc.get("brandConfig") or {}
            return {"appName": cfg.get("appName", ""), "color": cfg.get("color", ""), "iconPath": cfg.get("iconPath", "")}

    def set_brand_config(self, username: str, config: dict) -> bool:
        with self._lock:
            acc = self._data.get("accounts", {}).get(username)
            if not acc:
                return False
            acc["brandConfig"] = {k: str(config.get(k, ""))[:64] for k in ("appName", "color", "iconPath")}
            self._audit("brand_config", username, {})
            self._save()
            return True

    def _audit(self, action: str, username: str, detail: dict) -> None:
        audit = self._data.setdefault("audit", [])
        audit.append(
            {"ts": int(self.now()), "action": action, "username": username, "detail": detail}
        )
        if len(audit) > MAX_AUDIT_ENTRIES:
            del audit[:-MAX_AUDIT_ENTRIES]

    def audit_for(self, username: str) -> list:
        with self._lock:
            return [a for a in self._data.get("audit", []) if a.get("username") == username]

    def anomalies(self, window_seconds: int = 300, threshold: int = 5) -> list[dict]:
        """异常告警：窗口内同一账号登录失败次数达到阈值即返回告警条目。"""
        with self._lock:
            cutoff = self.now() - window_seconds
            counts: dict[str, int] = {}
            for a in self._data.get("audit", []):
                if a.get("action") == "login_failed" and a.get("ts", 0) >= cutoff:
                    counts[a.get("username", "")] = counts.get(a.get("username", ""), 0) + 1
            return [
                {"type": "login_failed_burst", "username": u, "count": c, "windowSeconds": window_seconds}
                for u, c in counts.items()
                if c >= threshold
            ]

    # ---------- 2.4 域名 / 2.5 隔离与容量 / 3.x 共享与群聊（数据层） ----------

    RESERVED_SUBDOMAINS = {
        "www", "api", "admin", "accounts", "notice", "memos", "todo", "magpie", "kuma",
        "vault", "mail", "email", "smtp", "root", "owner", "system", "hub", "app", "static",
        "blog", "ai", "portal", "download", "ops",
    }

    def validate_subdomain(self, prefix: str) -> tuple[bool, str]:
        p0 = (prefix or "").strip().lower()
        if not p0 or len(p0) > 24 or not all(c.isalnum() or c == "-" for c in p0) or p0.startswith("-") or p0.endswith("-"):
            return False, "invalid_prefix"
        if p0 in self.RESERVED_SUBDOMAINS:
            return False, "reserved_prefix"
        with self._lock:
            if any(v.get("prefix") == p0 for v in self._data.get("tenant_domains", {}).values()):
                return False, "prefix_taken"
        return True, ""

    def create_tenant_domain(self, username: str, prefix: str) -> dict:
        with self._lock:
            ok, error = self.validate_subdomain(prefix)
            if not ok:
                return {"ok": False, "error": error}
            p0 = (prefix or "").strip().lower()
            self._data.setdefault("tenant_domains", {})[p0] = {
                "prefix": p0, "username": username, "host": f"{p0}.example.com",
                "status": "pending_cert", "createdAt": int(self.now()),
            }
            self._audit("tenant_domain", username, {"host": f"{p0}.example.com"})
            self._save()
            return {"ok": True, "host": f"{p0}.example.com"}

    def set_custom_domain(self, username: str, domain: str) -> dict:
        d = (domain or "").strip().lower().rstrip(".")
        if not re.match(r"^(?=.{1,253}$)(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z0-9][a-z0-9-]{0,61}[a-z0-9]$", d):
            return {"ok": False, "error": "invalid_domain"}
        with self._lock:
            self._data.setdefault("custom_domains", {})[d] = {"domain": d, "username": username, "status": "pending_cname"}
            self._audit("custom_domain", username, {"domain": d})
            self._save()
            return {"ok": True, "domain": d}

    def record_ai_usage(self, username: str, tokens: int, model: str = "") -> None:
        with self._lock:
            usage = self._data.setdefault("ai_usage", {}).setdefault(username, {"tokens": 0, "requests": 0})
            usage["tokens"] = int(usage.get("tokens", 0)) + int(tokens or 0)
            usage["requests"] = int(usage.get("requests", 0)) + 1
            if model:
                usage["lastModel"] = model
            self._save()

    def get_ai_usage(self, username: str) -> dict:
        with self._lock:
            return dict(self._data.get("ai_usage", {}).get(username, {"tokens": 0, "requests": 0}))

    def delete_account(self, username: str) -> bool:
        clean = (username or "").strip()
        if not clean:
            return False
        with self._lock:
            acc = self._data.get("accounts", {}).pop(clean, None)
            if acc is None:
                return False
            for app in self._data.get("applications", {}).values():
                if app.get("username") == clean and app.get("status") != "rejected":
                    app["status"] = "revoked"
                    app.pop("sealedPassword", None)
            self._data.get("bindings", {}).pop(clean, None)
            self._data.get("ai_usage", {}).pop(clean, None)
            for key_map in ("tenant_domains", "custom_domains"):
                bucket = self._data.get(key_map)
                if isinstance(bucket, dict):
                    for k in [dk for dk, dv in bucket.items() if isinstance(dv, dict) and dv.get("username") == clean]:
                        bucket.pop(k, None)
            self._data.setdefault("deleted_accounts", {})[clean] = {"deletedAt": int(self.now())}
            self._audit("account_deleted", clean, {})
            self._save()
            return True

    def list_accounts_admin(self) -> list[dict]:
        with self._lock:
            accounts = self._data.get("accounts", {})
            out: list[dict] = []
            for uname in sorted(accounts.keys(), key=lambda u: (0 if u == ADMIN_USERNAME else 1, u.lower())):
                acc = accounts[uname] or {}
                cfg = acc.get("brandConfig") or {}
                is_admin = uname == ADMIN_USERNAME or acc.get("accountType") == "admin"
                is_friend = not is_admin
                services = sorted((acc.get("serviceCredentials") or {}).keys())
                domain = f"{uname}.example.com" if is_friend else "example.com"
                out.append({
                    "username": uname,
                    "accountType": "friend" if is_friend else "admin",
                    "email": acc.get("email", ""),
                    "appName": cfg.get("appName", ""),
                    "color": cfg.get("color", ""),
                    "iconPath": cfg.get("iconPath", ""),
                    "vanblogPort": acc.get("vanblogPort", 0),
                    "domain": domain,
                    "services": services,
                    "createdAt": int(acc.get("createdAt", 0) or 0),
                })
            return out

    # ---------- 2.5.4 密码找回 / 2.3.3 朋友空白专属版 ----------

    def set_account_email(self, username: str, email: str) -> bool:
        with self._lock:
            acc = self._data.get("accounts", {}).get(username)
            if not acc:
                return False
            acc["email"] = normalize_email(email)
            self._save()
            return True

    def request_password_reset(self, username: str) -> dict:
        with self._lock:
            acc = self._data.get("accounts", {}).get(username)
            if not acc or not acc.get("email"):
                return {"ok": False, "error": "account_or_email_missing"}
            try:
                code = self.request_email_code(acc["email"], "reset")
            except ValueError as e:
                return {"ok": False, "error": str(e)}
            return {"ok": True, "email": acc["email"], "code": code}  # code 由调用方交给发信模块

    def reset_password(self, username: str, code: str, new_password: str) -> dict:
        pw_err = validate_password_policy(new_password)
        if pw_err:
            return {"ok": False, "error": pw_err}
        with self._lock:
            acc = self._data.get("accounts", {}).get(username)
            if not acc or not acc.get("email"):
                return {"ok": False, "error": "account_or_email_missing"}
            if not self.verify_email_code(acc["email"], code, expected_purpose="reset"):
                return {"ok": False, "error": "invalid_code"}
            salt, h = hash_password(new_password)
            acc["passwordSalt"], acc["passwordHash"] = salt, h
            acc["failedAttempts"] = 0
            acc["lockoutUntilEpoch"] = 0
            acc["sessionEpoch"] = int(acc.get("sessionEpoch", 0)) + 1   # 吊销全部旧会话
            self._audit("password_reset", username, {})
            self._save()
            return {"ok": True}

    def set_account_type(self, username: str, account_type: str) -> bool:
        with self._lock:
            acc = self._data.get("accounts", {}).get(username)
            if not acc:
                return False
            acc["accountType"] = "friend" if account_type == "friend" else "admin"
            self._save()
            return True

    def set_account_allow_main_todo(self, username: str, allowed: bool) -> bool:
        with self._lock:
            acc = self._data.get("accounts", {}).get(username)
            if not acc:
                return False
            acc["allowMainTodo"] = bool(allowed)
            if not allowed:
                acc.pop("mainTodoTokenHash", None)
                self._data.get("bindings", {}).get(username, {}).pop("vikunja_main_delegated", None)
                self._audit("todo_main_access_revoked", username, {"allowMainTodo": False})
            else:
                self._audit("todo_access_updated", username, {"allowMainTodo": True})
            self._save()
            return True

    def issue_delegated_main_todo_token(self, username: str) -> str:
        """#128：为被允许共享主待办库的非主账号签发专属可吊销委托令牌（不直接暴露主账号真实 tk_）。"""
        with self._lock:
            acc = self._data.get("accounts", {}).get(username)
            if not acc:
                return ""
            existing_hash = str(acc.get("mainTodoTokenHash") or "")
            existing_binding = self._data.get("bindings", {}).get(username, {}).get("vikunja_main_delegated")
            if existing_hash and existing_binding and existing_binding.get("sealed"):
                try:
                    existing_tok = open_sealed(existing_binding["sealed"], self.master_key)
                    if existing_tok.startswith(DELEGATED_MAIN_TODO_PREFIX):
                        return existing_tok
                except Exception:
                    pass
            tok = f"{DELEGATED_MAIN_TODO_PREFIX}{username}_{secrets.token_hex(24)}"
            acc["mainTodoTokenHash"] = hashlib.sha256(tok.encode("utf-8")).hexdigest()
            self._data.setdefault("bindings", {}).setdefault(username, {})["vikunja_main_delegated"] = {
                "sealed": seal(tok, self.master_key),
                "updatedAt": int(self.now()),
            }
            self._audit("todo_main_token_issued", username, {"shared": True, "delegated": True})
            self._save()
            return tok

    def resolve_delegated_main_todo_token(self, token: str) -> str:
        """校验委托令牌并返回主账号真实 Vikunja 令牌；已撤销/不匹配/账号不存在返回空串。"""
        raw = (token or "").strip()
        if not raw.startswith(DELEGATED_MAIN_TODO_PREFIX):
            return ""
        rest = raw[len(DELEGATED_MAIN_TODO_PREFIX):]
        # 令牌格式: hubmt_<username>_<48位hex>
        if "_" not in rest:
            return ""
        username, _ = rest.rsplit("_", 1)
        if not username:
            return ""
        digest = hashlib.sha256(raw.encode("utf-8")).hexdigest()
        with self._lock:
            acc = self._data.get("accounts", {}).get(username)
            if not acc:
                return ""
            if acc.get("accountType") != "admin" and acc.get("allowMainTodo", True) is False:
                return ""
            stored_hash = str(acc.get("mainTodoTokenHash") or "")
            if not stored_hash or not hmac.compare_digest(stored_hash, digest):
                return ""
        return self.get_service_credential(ADMIN_USERNAME, "vikunja")

    def features_for(self, username: str) -> dict:
        with self._lock:
            acc = self._data.get("accounts", {}).get(username)
            if not acc:
                return {"notifications": False, "ops": False, "whitelabel": False}
            is_admin = acc.get("accountType", "admin" if username == ADMIN_USERNAME else "friend") == "admin"
            return {"notifications": is_admin, "ops": is_admin, "whitelabel": not is_admin}

    def feature_allowed(self, username: str, feature: str) -> bool:
        """2.3.3 服务端接口级拒绝：朋友账号的 notifications / ops 一律拒绝。"""
        return bool(self.features_for(username).get(feature, False))


def send_resend_email(api_key: str, to: str, subject: str, html: str, mail_from: str = "admin@example.com") -> dict:
    """Resend 发信（标准库 urllib）。未配 API key 时返回错误，不抛异常。"""
    if not api_key:
        return {"ok": False, "error": "resend api key not configured"}
    payload = json.dumps({"from": mail_from, "to": [to], "subject": subject, "html": html}).encode("utf-8")
    req = urllib.request.Request(
        "https://api.resend.com/emails", data=payload,
        headers={"Authorization": "Bearer " + api_key, "Content-Type": "application/json", "User-Agent": "LiuKoushuiHub-hub-accounts/1.0"}, method="POST",
    )
    try:
        with urllib.request.urlopen(req, timeout=20) as r:
            return {"ok": True, "result": json.loads(r.read().decode("utf-8"))}
    except urllib.error.HTTPError as e:
        return {"ok": False, "status": e.code, "error": e.read().decode("utf-8", "replace")[:200]}
    except Exception as e:  # noqa: BLE001
        return {"ok": False, "error": str(e)[:200]}


class HubAccountsHandler(BaseHTTPRequestHandler):
    store: HubAccountsStore | None = None
    admin_token: str = ""
    signing_secret: str = ""
    rate_limiter: SlidingWindowRateLimiter | None = None
    resend_api_key: str = ""
    mail_from: str = "admin@example.com"
    enable_provisioning: bool = False

    def _send_email(self, to: str, subject: str, html: str) -> dict:
        return send_resend_email(self.resend_api_key, to, subject, html, self.mail_from)

    def _send(self, code: int, payload: dict) -> None:
        body = json.dumps(payload, ensure_ascii=False).encode("utf-8")
        self.send_response(code)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def _body(self) -> dict:
        raw_len = (self.headers.get("Content-Length") or "0").strip()
        n = int(raw_len)
        if n < 0 or n > MAX_REQUEST_BODY_BYTES:
            raise ValueError("invalid content length")
        raw = self.rfile.read(n).decode("utf-8") if n > 0 else ""
        parsed = json.loads(raw or "{}")
        if not isinstance(parsed, dict):
            raise ValueError("json body must be an object")
        return parsed

    def _client_ip(self) -> str:
        remote = self.client_address[0]
        if remote in ("127.0.0.1", "::1"):
            real_ip = (self.headers.get("X-Real-IP") or "").strip()
            if real_ip:
                return real_ip
            xff = (self.headers.get("X-Forwarded-For") or "").split(",")[0].strip()
            if xff:
                return xff
        return remote

    def _bearer_token(self) -> str:
        auth = self.headers.get("Authorization", "")
        if auth.startswith("Bearer "):
            return auth[7:].strip()
        return ""

    def _is_admin(self, route: str = "") -> bool:
        # Fail-closed：服务端未配置 admin_token 时一律拒绝所有管理请求
        if not self.admin_token:
            return False
        token = self._bearer_token()
        if token and _safe_compare_digest(token, self.admin_token):
            return True
        header_tok = (self.headers.get("X-Admin-Token") or "").strip()
        if header_tok and _safe_compare_digest(header_tok, self.admin_token):
            return True
        # 仅对 5 个手机端审批/账号管理路由允许主账号会话 Token，其余仍限 admin_token + Tailscale
        if route not in MOBILE_ADMIN_PATHS:
            return False
        actor = self._auth_user()
        if not actor or self.store is None:
            return False
        if not (actor == ADMIN_USERNAME and self.store.feature_allowed(actor, "ops")):
            return False
        if self.rate_limiter is not None and not self.rate_limiter.allow(f"admin:{self._client_ip()}"):
            return False
        return True

    def _auth_user(self) -> str | None:
        token = self._bearer_token()
        if not token or self.store is None:
            return None
        return self.store.authenticate_session(token)

    def _require_session(self) -> str | None:
        actor = self._auth_user()
        if not actor:
            self._send(401, {"ok": False, "error": "unauthorized"})
            return None
        return actor

    def _signed(self, body: dict) -> bool:
        if not self.signing_secret:
            return False
        raw = json.dumps(body, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
        return _safe_compare_digest(
            self.headers.get("X-Hub-Signature", ""),
            hmac.new(self.signing_secret.encode(), raw, hashlib.sha256).hexdigest(),
        )

    def _query_params(self) -> dict[str, str]:
        parsed = urllib.parse.urlsplit(self.path)
        return {k: v[0] for k, v in urllib.parse.parse_qs(parsed.query, keep_blank_values=True).items() if v}

    def do_GET(self):
        parsed = urllib.parse.urlsplit(self.path)
        route = parsed.path
        q = self._query_params()

        if route.startswith("/api/hub-accounts/icons/"):
            fname = route.rsplit("/", 1)[-1]
            if not re.match(r"^[a-f0-9]{16,32}\.(png|jpg|webp)$", fname):
                return self._send(404, {"ok": False, "error": "not found"})
            icon_file = Path(self.store.path).resolve().parent / "icons" / fname
            if not icon_file.is_file():
                return self._send(404, {"ok": False, "error": "not found"})
            ctype = {"png": "image/png", "jpg": "image/jpeg", "webp": "image/webp"}[fname.rsplit(".", 1)[-1]]
            raw = icon_file.read_bytes()
            self.send_response(200)
            self.send_header("Content-Type", ctype)
            self.send_header("Content-Length", str(len(raw)))
            self.send_header("Cache-Control", "public, max-age=86400")
            self.end_headers()
            self.wfile.write(raw)
            return
        if route == "/api/hub-accounts/health":
            return self._send(200, {"ok": True, "service": "hub-accounts", "version": 1})
        elif route == "/api/hub-accounts/internal/todo-token-exchange":
            # 仅允许本机环回 OpenResty internal subrequest 调用，严禁任何外部或经代理转发请求
            if self.client_address[0] not in ("127.0.0.1", "::1"):
                return self._send(403, {"ok": False, "error": "forbidden"})
            if self.headers.get("X-Forwarded-For") or self.headers.get("X-Real-IP"):
                return self._send(403, {"ok": False, "error": "forbidden"})
            delegated = self._bearer_token()
            resolved = self.store.resolve_delegated_main_todo_token(delegated) if self.store else ""
            if not resolved:
                return self._send(401, {"ok": False, "error": "main_todo_access_revoked"})
            body = b'{"ok":true}'
            self.send_response(200)
            self.send_header("Content-Type", "application/json; charset=utf-8")
            self.send_header("X-Resolved-Vikunja-Token", resolved)
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)
            return
        elif route == "/api/hub-accounts/admin/alerts":
            if not self._is_admin(route):
                return self._send(403, {"ok": False, "error": "forbidden"})
            return self._send(200, {"ok": True, "alerts": self.store.anomalies()})
        elif route == "/api/hub-accounts/admin/applications":
            if not self._is_admin(route):
                return self._send(403, {"ok": False, "error": "forbidden"})
            status = q.get("status") or None
            return self._send(200, {"ok": True, "applications": self.store.list_applications(status)})
        elif route == "/api/hub-accounts/admin/accounts":
            if not self._is_admin(route):
                return self._send(403, {"ok": False, "error": "forbidden"})
            return self._send(200, {"ok": True, "accounts": self.store.list_accounts_admin()})
        elif route == "/api/hub-accounts/admin/provision/job":
            if not self._is_admin(route):
                return self._send(403, {"ok": False, "error": "forbidden"})
            job_id = q.get("jobId", "")
            job = self.store.get_provision_job(job_id)
            if not job:
                return self._send(404, {"ok": False, "error": "job not found"})
            return self._send(200, {"ok": True, "job": job})
        elif route == "/api/hub-accounts/admin/provision/jobs":
            if not self._is_admin(route):
                return self._send(403, {"ok": False, "error": "forbidden"})
            return self._send(200, {"ok": True, "jobs": self.store.list_provision_jobs(q.get("email", ""))})
        elif route == "/api/hub-accounts/features":
            if self._is_admin(route):
                target = q.get("username") or self._auth_user() or ""
                return self._send(200, {
                    "ok": True,
                    "features": self.store.features_for(target),
                    "brandConfig": self.store.brand_config_for(target),
                })
            actor = self._require_session()
            if not actor:
                return
            return self._send(200, {
                "ok": True,
                "features": self.store.features_for(actor),
                "brandConfig": self.store.brand_config_for(actor),
            })
        elif route in ("/api/hub-accounts/ops/status", "/api/hub-accounts/notifications/status"):
            actor = self._require_session()
            if not actor:
                return
            feature = "ops" if route.endswith("/ops/status") else "notifications"
            if not self.store.feature_allowed(actor, feature):
                return self._send(403, {"ok": False, "error": "feature_forbidden", "feature": feature})
            return self._send(200, {"ok": True, "feature": feature, "allowed": True})
        else:
            return self._send(404, {"ok": False, "error": "not found"})

    def do_POST(self):
        if self.rate_limiter is not None and not self.rate_limiter.allow(self._client_ip()):
            return self._send(429, {"ok": False, "error": "rate limited"})
        try:
            body = self._body()
        except Exception:
            return self._send(400, {"ok": False, "error": "bad json"})
        if not self._signed(body):
            return self._send(401, {"ok": False, "error": "bad signature"})
        route = urllib.parse.urlsplit(self.path).path
        if route == "/api/hub-accounts/login":
            return self._send(200, self.store.login(
                body.get("username", ""), body.get("password", "")
            ))
        if route == "/api/hub-accounts/email/request":
            email = body.get("email", "")
            if not valid_email(email):
                return self._send(400, {"ok": False, "error": "invalid email"})
            purpose = str(body.get("purpose", "apply") or "apply")
            if purpose != "apply":
                return self._send(400, {"ok": False, "error": "invalid purpose"})
            try:
                code = self.store.request_email_code(email, purpose)
            except ValueError as e:
                if str(e) == "cooldown":
                    return self._send(429, {"ok": False, "error": "cooldown", "retryAfterSeconds": EMAIL_CODE_COOLDOWN_SECONDS})
                return self._send(400, {"ok": False, "error": str(e)})
            sent = self._send_email(
                normalize_email(email),
                "LiuKoushuiHub 邮箱验证码",
                f"<p>你的验证码是 <b>{code}</b>，{EMAIL_CODE_TTL_SECONDS // 60} 分钟内有效，请勿泄露。</p>",
            )
            if not sent.get("ok"):
                return self._send(502, {"ok": False, "error": "email send failed", "detail": str(sent.get("error", ""))[:160]})
            return self._send(200, {"ok": True, "email": normalize_email(email), "expiresIn": EMAIL_CODE_TTL_SECONDS})
        if route == "/api/hub-accounts/email/verify":
            purpose = str(body.get("purpose", "apply") or "apply")
            ok = self.store.verify_email_code(body.get("email", ""), body.get("code", ""), expected_purpose=purpose)
            return self._send(200, {"ok": ok})
        if route == "/api/hub-accounts/password/reset/request":
            r = self.store.request_password_reset(body.get("username", ""))
            if r.get("ok"):
                self._send_email(
                    r["email"],
                    "LiuKoushuiHub 密码重置验证码",
                    f"<p>你的密码重置验证码是 <b>{r['code']}</b>，10 分钟内有效。</p>",
                )
            # 统一返回 200 且不回显邮箱，防止用户名枚举与邮箱泄漏
            return self._send(200, {"ok": True, "expiresIn": EMAIL_CODE_TTL_SECONDS})
        if route == "/api/hub-accounts/password/reset":
            res = self.store.reset_password(body.get("username", ""), body.get("code", ""), body.get("newPassword", ""))
            code = 200 if res.get("ok") else (400 if "password must be" in str(res.get("error", "")) else 200)
            return self._send(code, res)
        if route == "/api/hub-accounts/icon/upload":
            email = normalize_email(body.get("email", ""))
            if not self.store.is_email_verified(email, required_purpose="apply"):
                return self._send(403, {"ok": False, "error": "email not verified"})
            b64 = str(body.get("imageBase64", "") or "").strip()
            if not b64 or len(b64) > 800_000:
                return self._send(400, {"ok": False, "error": "invalid image size"})
            try:
                img_bytes = base64.b64decode(b64, validate=True)
            except Exception:
                return self._send(400, {"ok": False, "error": "invalid base64"})
            if len(img_bytes) > 512 * 1024:
                return self._send(400, {"ok": False, "error": "image too large"})
            if img_bytes.startswith(b"\x89PNG\r\n\x1a\n"):
                ext = "png"
            elif img_bytes.startswith(b"\xff\xd8\xff"):
                ext = "jpg"
            elif img_bytes[:4] == b"RIFF" and img_bytes[8:12] == b"WEBP":
                ext = "webp"
            else:
                return self._send(400, {"ok": False, "error": "unsupported image format"})
            digest = hashlib.sha256(img_bytes).hexdigest()[:20]
            fname = f"{digest}.{ext}"
            icons_dir = Path(self.store.path).resolve().parent / "icons"
            icons_dir.mkdir(parents=True, exist_ok=True)
            (icons_dir / fname).write_bytes(img_bytes)
            self.store._audit("icon_upload", email, {"file": fname, "bytes": len(img_bytes)})
            self.store._save()
            return self._send(200, {"ok": True, "iconPath": f"/api/hub-accounts/icons/{fname}"})
        if route == "/api/hub-accounts/apply":
            return self._send(200, self.store.submit_application(
                body.get("username", ""), body.get("email", ""), body.get("appName", ""),
                body.get("color", ""), body.get("iconPath", ""), body.get("purpose", ""),
                body.get("password", ""),
            ))
        if route == "/api/hub-accounts/admin/review":
            if not self._is_admin(route):
                return self._send(403, {"ok": False, "error": "forbidden"})
            email = normalize_email(body.get("email", ""))
            decision = str(body.get("decision", "") or "").strip()
            note = str(body.get("note", "") or "")
            provision_flag = body.get("provision")
            should_provision = decision == "approved" and (
                self.enable_provisioning if provision_flag is None else bool(provision_flag)
            )
            if should_provision:
                with self.store._lock:
                    app = dict((self.store._data.get("applications") or {}).get(email) or {})
                if not app:
                    return self._send(404, {"ok": False, "error": "application not found"})
                if app.get("status") == "approved" and self.store.has_account(str(app.get("username", ""))):
                    # 仅在申请已 approved 且账号已存在时拦截重复审批；半失败仍为 pending 的申请允许重试补开通
                    return self._send(400, {"ok": False, "error": "already_approved"})
                job = self.store.create_provision_job(email)
                if not job.get("ok"):
                    return self._send(404, job)
                if not job.get("reused"):
                    import apply_handler  # 延迟导入避免模块加载循环
                    env = apply_handler._load_env()
                    threading.Thread(
                        target=_run_provision_job,
                        args=(self.store, job["jobId"], email, note, env),
                        daemon=True,
                        name=f"provision-{job['jobId']}",
                    ).start()
                # C10：审批立即返回，后台逐服务开通并落盘每步状态
                return self._send(202, {"ok": True, "status": "accepted", "jobId": job["jobId"], "queued": True})
            result = self.store.review_application(email, decision, note)
            if result.get("ok"):
                ok = decision == "approved"
                safe_note = _html.escape(note or "请修改后重新申请", quote=True)
                self._send_email(email,
                                 "LiuKoushuiHub 申请" + ("已通过" if ok else "被拒绝"),
                                 "<p>你的多账号申请" + ("已通过，待管理员执行开通。" if ok else "未通过：" + safe_note) + "</p>")
            return self._send(200, result)
        if route == "/api/hub-accounts/admin/provision/retry":
            if not self._is_admin(route):
                return self._send(403, {"ok": False, "error": "forbidden"})
            job_id = str(body.get("jobId", "") or "")
            job = self.store.requeue_failed_provision_job(job_id)
            if not job:
                existing_job = self.store.get_provision_job(job_id)
                if not existing_job:
                    return self._send(404, {"ok": False, "error": "job not found"})
                return self._send(400, {"ok": False, "error": "job_not_failed"})
            import apply_handler
            env = apply_handler._load_env()
            threading.Thread(
                target=_run_provision_job,
                args=(self.store, job_id, str(job.get("email", "")), "", env),
                daemon=True,
                name=f"provision-retry-{job_id}",
            ).start()
            return self._send(200, {"ok": True, "jobId": job_id, "status": "queued"})
        if route == "/api/hub-accounts/admin/brand":
            if not self._is_admin(route):
                return self._send(403, {"ok": False, "error": "forbidden"})
            cfg = body.get("config", {})
            if not isinstance(cfg, dict):
                return self._send(400, {"ok": False, "error": "invalid config"})
            return self._send(200, {"ok": self.store.set_brand_config(body.get("username", ""), cfg)})
        if route == "/api/hub-accounts/admin/todo-access":
            if not self._is_admin(route):
                return self._send(403, {"ok": False, "error": "forbidden"})
            target_user = str(body.get("username", "") or "").strip()
            allow_flag = bool(body.get("allowMainTodo", False))
            ok = self.store.set_account_allow_main_todo(target_user, allow_flag)
            return self._send(200 if ok else 404, {"ok": ok, "username": target_user, "allowMainTodo": allow_flag})
        if route == "/api/hub-accounts/admin/account/delete":
            if not self._is_admin(route):
                return self._send(403, {"ok": False, "error": "forbidden"})
            target_user = str(body.get("username", "") or "").strip()
            if target_user == ADMIN_USERNAME:
                return self._send(400, {"ok": False, "error": "cannot_delete_main_account"})
            reclaim_flag = body.get("reclaim")
            should_reclaim = self.enable_provisioning if reclaim_flag is None else bool(reclaim_flag)
            if should_reclaim:
                import reclaim_handler  # 延迟导入避免加载循环
                env = reclaim_handler._load_env()
                _, out = reclaim_handler.reclaim_account(self.store, target_user, run=True, env=env)
                if out.get("ok"):
                    return self._send(200, out)
                err = out.get("error", "")
                code = 404 if err == "account_not_found" else 400
                return self._send(code, out)
            if not self.store.has_account(target_user):
                return self._send(404, {"ok": False, "error": "account_not_found"})
            deleted = self.store.delete_account(target_user)
            return self._send(200 if deleted else 400, {"ok": deleted, "username": target_user, "deleted": deleted})

        # 其余写操作强制会话鉴权，actor/owner/inviter/sender 严格由服务端会话绑定
        actor = self._require_session()
        if not actor:
            return
        if route == "/api/hub-accounts/todo/login":
            # B6：待办板块内登录。2026-12-18 拍板：主数据库与主账号配同一个令牌（同等操作能力）
            with self.store._lock:
                acc = dict((self.store._data.get("accounts") or {}).get(actor) or {})
            acct_type = str(acc.get("accountType", "friend"))
            requested_user = str(body.get("username", "") or actor).strip()
            if requested_user != actor:
                return self._send(403, {"ok": False, "error": "username_mismatch"})
            mode = str(body.get("mode", "private") or "private")
            import apply_handler
            env = apply_handler._load_env()
            if mode == "main":
                if acct_type != "admin" and acc.get("allowMainTodo", True) is False:
                    return self._send(403, {"ok": False, "error": "main_db_forbidden"})
                # #128：主账号仍直接返回真实主库 tk_；授权的非主账号签发专属可吊销委托令牌 hubmt_<user>_<hex>
                main_token = self.store.get_service_credential(ADMIN_USERNAME, "vikunja")
                if main_token:
                    if actor == ADMIN_USERNAME or acct_type == "admin":
                        with self.store._lock:
                            self.store._audit("todo_main_token_issued", actor, {"shared": True, "acctType": acct_type})
                            self.store._save()
                        return self._send(200, {"ok": True, "token": main_token, "created": False, "groups": [], "shared": True, "projectId": 1})
                    delegated = self.store.issue_delegated_main_todo_token(actor)
                    return self._send(200, {"ok": True, "token": delegated, "created": False, "groups": [], "shared": True, "delegated": True, "projectId": 1})
                if acct_type != "admin" or not str(body.get("password", "") or "").strip():
                    return self._send(409, {"ok": False, "error": "main_db_not_ready"})
                # 管理员兜底：主库令牌还未在服务端建立且提供了非空密码时，走一次待办登录并记住
            res = apply_handler.todo_login(
                actor, str(acc.get("email", "")), str(body.get("password", "") or ""), env,
                create_if_missing=(mode == "private" or acct_type == "admin"),
            )
            if not res.get("ok"):
                code = 403 if res.get("error") == "login_failed" else 400
                return self._send(code, {"ok": False, **res})
            if acct_type == "admin" and mode == "main" and res.get("token"):
                # 管理员默认主库：把主库令牌保存在服务端，供选择主数据库的朋友共用
                self.store.set_service_credential(actor, "vikunja", str(res.get("token", "")))
            return self._send(200, {
                "ok": True, "token": res.get("token", ""), "created": bool(res.get("created")),
                "groups": res.get("groups", []), "projectId": int(res.get("projectId", 0) or 0),
            })
        return self._send(404, {"ok": False, "error": "not found"})


def _run_provision_job(store: HubAccountsStore, job_id: str, email: str, note: str, env: dict) -> None:
    """C10：后台逐服务开通线程；每一步进度落盘，异常落 failed，不阻塞 HTTP 审批响应。"""
    import apply_handler
    store.update_provision_job(job_id, status="running")

    def progress(step: str, status: str, detail: str = "") -> None:
        store.set_provision_step(job_id, step, status, detail)

    try:
        code, out = apply_handler.approve_application(
            store, email, note=note, run=True, env=env, progress=progress, resume=True
        )
        if code == 0 and out.get("ok"):
            store.update_provision_job(
                job_id,
                status="succeeded",
                error="",
                result={
                    "username": out.get("username", ""),
                    "subdomain": out.get("subdomain", ""),
                    "userChosenPassword": out.get("userChosenPassword", False),
                },
            )
        else:
            store.update_provision_job(job_id, status="failed", error=str(out.get("error", "provision_failed"))[:300])
    except Exception as e:  # noqa: BLE001
        store.update_provision_job(job_id, status="failed", error=str(e)[:300])


def make_server(host: str, port: int, store: HubAccountsStore, admin_token: str = "", signing_secret: str = "",
                resend_api_key: str = "", mail_from: str = "admin@example.com",
                enable_provisioning: bool = False) -> HTTPServer:
    handler = type("BoundHubAccountsHandler", (HubAccountsHandler,), {
        "store": store, "admin_token": admin_token, "signing_secret": signing_secret,
        "rate_limiter": SlidingWindowRateLimiter(),
        "resend_api_key": resend_api_key, "mail_from": mail_from,
        "enable_provisioning": enable_provisioning,
    })
    return ThreadingHTTPServer((host, port), handler)


def main() -> int:
    global ADMIN_USERNAME
    ap = argparse.ArgumentParser()
    ap.add_argument("--host", default="127.0.0.1")
    ap.add_argument("--port", type=int, default=8787)
    ap.add_argument("--data-file", default="/data/hub-accounts/accounts.json")
    args = ap.parse_args()
    env = load_env_file()
    ADMIN_USERNAME = env.get("HUB_ACCOUNTS_ADMIN_USER", "LiuKoushui").strip() or "LiuKoushui"
    master_key_b64 = env.get("HUB_ACCOUNTS_MASTER_KEY", "").strip()
    admin_token = env.get("HUB_ACCOUNTS_ADMIN_TOKEN", "").strip()
    signing_secret = env.get("HUB_ACCOUNTS_SIGNING_SECRET", "").strip()
    if not master_key_b64 or not admin_token or not signing_secret:
        raise SystemExit("HUB_ACCOUNTS_MASTER_KEY, HUB_ACCOUNTS_ADMIN_TOKEN, and HUB_ACCOUNTS_SIGNING_SECRET must be non-empty")
    master_key = _unb64(master_key_b64)
    store = HubAccountsStore(args.data_file, master_key)
    store.mark_stale_provision_jobs_failed()
    srv = make_server(args.host, args.port, store, admin_token, signing_secret,
                      env.get("RESEND_API_KEY", ""), env.get("HUB_ACCOUNTS_MAIL_FROM", "admin@example.com"),
                      enable_provisioning=True)
    srv.serve_forever()
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
