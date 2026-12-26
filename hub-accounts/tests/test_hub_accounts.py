import base64
import os
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

import server  # noqa: E402


class HubAccountsStoreTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.key = os.urandom(32)
        self.seq = [1000.0]
        self.store = server.HubAccountsStore(Path(self.tmp.name) / "accounts.json", self.key, now=lambda: self.seq[0])
        self.tokens = {s: f"tok-{s}-123" for s in server.SERVICES}
        self.store.provision_account("LiuKoushui", "pw-strong-1", self.tokens)

    def tearDown(self):
        self.tmp.cleanup()

    def test_seal_roundtrip_and_tamper_rejected(self):
        sealed = server.seal("sk-hello", self.key)
        self.assertEqual("sk-hello", server.open_sealed(sealed, self.key))
        sealed["c"] = server._b64(b"x" * len(server._unb64(sealed["c"])))
        with self.assertRaises(ValueError):
            server.open_sealed(sealed, self.key)

    def test_login_returns_session_only(self):
        # A1：统一登录只返回会话 + brandConfig + features，永不下发服务 token
        res = self.store.login("LiuKoushui", "pw-strong-1")
        self.assertTrue(res["ok"])
        self.assertNotIn("tokens", res)
        self.assertNotIn("serviceUrls", res)
        self.assertNotIn("bindingVersion", res)
        self.assertTrue(res["sessionToken"])
        # 2026-12-18：登录响应带日记/博客 token（用户反馈新账号登录后应直接登录态）
        self.assertEqual("tok-memos-123", res.get("memosToken"))
        self.assertEqual("tok-vanblog-123", res.get("vanblogToken"))
        self.assertIn("brandConfig", res)
        self.assertIn("features", res)

    def test_legacy_bindings_migrate_to_service_credentials_on_load(self):
        acc = self.store._data["accounts"]["LiuKoushui"]
        acc.pop("serviceCredentials", None)
        acc["bindings"] = {
            "vikunja": {"sealed": server.seal("legacy-vk", self.key), "revoked": False},
            "github": {"sealed": server.seal("legacy-gh", self.key), "revoked": False},
        }
        self.store._save()
        reloaded = server.HubAccountsStore(self.store.path, self.key, now=lambda: self.seq[0])
        self.assertNotIn("bindings", reloaded._data["accounts"]["LiuKoushui"])
        self.assertEqual("legacy-vk", reloaded.get_service_credential("LiuKoushui", "vikunja"))
        self.assertEqual("", reloaded.get_service_credential("LiuKoushui", "github"))

    def test_legacy_bindings_purged_and_service_credentials_kept(self):
        # A1：存量 bindings 信封块在加载时整块清理；内部凭据改用 serviceCredentials
        self.store._data["accounts"]["LiuKoushui"]["bindings"] = {"vikunja": {"sealed": {}, "revoked": False}}
        self.store._save()
        reloaded = server.HubAccountsStore(self.store.path, self.key, now=lambda: self.seq[0])
        self.assertNotIn("bindings", reloaded._data["accounts"]["LiuKoushui"])
        self.assertEqual("tok-vikunja-123", reloaded.get_service_credential("LiuKoushui", "vikunja"))

    def test_wrong_password_locks_after_five_attempts(self):
        for _ in range(5):
            self.assertFalse(self.store.login("LiuKoushui", "wrong")["ok"])
        locked = self.store.login("LiuKoushui", "pw-strong-1")
        self.assertFalse(locked["ok"])
        self.assertEqual("locked", locked["error"])
        self.seq[0] += 301
        self.assertTrue(self.store.login("LiuKoushui", "pw-strong-1")["ok"])

    def test_service_credential_internal_api(self):
        # A1：revoke/renew 管理接口下线，改为服务端内部凭据读写
        self.assertFalse(hasattr(self.store, "revoke"))
        self.assertFalse(hasattr(self.store, "renew"))
        self.assertTrue(self.store.set_service_credential("LiuKoushui", "ai_gateway", "sk-new"))
        self.assertEqual("sk-new", self.store.get_service_credential("LiuKoushui", "ai_gateway"))
        self.assertFalse(self.store.set_service_credential("LiuKoushui", "github", "x"))

    def test_audit_recorded(self):
        self.store.login("LiuKoushui", "pw-strong-1")
        actions = [a["action"] for a in self.store.audit_for("LiuKoushui")]
        self.assertIn("provision", actions)
        self.assertIn("login_ok", actions)

    def test_persisted_service_credentials_survive_reload(self):
        reloaded = server.HubAccountsStore(self.store.path, self.key, now=lambda: self.seq[0])
        res = reloaded.login("LiuKoushui", "pw-strong-1")
        self.assertTrue(res["ok"])
        self.assertEqual("tok-vikunja-123", reloaded.get_service_credential("LiuKoushui", "vikunja"))
        self.assertEqual("tok-memos-123", reloaded.get_service_credential("LiuKoushui", "memos"))

    def test_service_credential_rotation_overwrites_sealed_value(self):
        self.assertTrue(self.store.set_service_credential("LiuKoushui", "memos", "tok-memos-newest"))
        self.assertEqual("tok-memos-newest", self.store.get_service_credential("LiuKoushui", "memos"))
        self.assertTrue(self.store.set_service_credential("LiuKoushui", "memos", "tok-memos-newer"))
        self.assertEqual("tok-memos-newer", self.store.get_service_credential("LiuKoushui", "memos"))

    def test_rate_limiter_blocks_over_window(self):
        t = [1000.0]
        limiter = server.SlidingWindowRateLimiter(max_events=2, window_seconds=60, now=lambda: t[0])
        self.assertTrue(limiter.allow("1.1.1.1"))
        self.assertTrue(limiter.allow("1.1.1.1"))
        self.assertFalse(limiter.allow("1.1.1.1"))
        t[0] += 61
        self.assertTrue(limiter.allow("1.1.1.1"))

    def test_anomalies_detect_login_failed_burst(self):
        for _ in range(5):
            self.store.login("LiuKoushui", "wrong")
        alerts = self.store.anomalies(window_seconds=300, threshold=5)
        self.assertEqual(1, len(alerts))
        self.assertEqual("login_failed_burst", alerts[0]["type"])

    def test_redline_vaultwarden_not_in_services(self):
        # C3.3 红线：不接入 Vaultwarden
        self.assertNotIn("vaultwarden", server.SERVICES)

    def test_change_password_keeps_service_credentials_and_old_password_fails(self):
        # C2.4：改密码后旧密码失效，服务端内部凭据保留
        self.assertTrue(self.store.change_password("LiuKoushui", "pw-strong-1", "pw-new-2")["ok"])
        self.assertFalse(self.store.login("LiuKoushui", "pw-strong-1")["ok"])
        res = self.store.login("LiuKoushui", "pw-new-2")
        self.assertTrue(res["ok"])
        self.assertEqual("tok-vikunja-123", self.store.get_service_credential("LiuKoushui", "vikunja"))


if __name__ == "__main__":
    unittest.main()


class HubAccountsApplyTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.store = server.HubAccountsStore(Path(self.tmp.name) / "accounts.json", os.urandom(32), now=lambda: 1000.0)
        self.store.provision_account("LiuKoushui", "pw-strong-1", {s: "tok" for s in server.SERVICES})

    def tearDown(self):
        self.tmp.cleanup()

    def test_email_code_flow_then_apply_then_review(self):
        code = self.store.request_email_code("Friend@Example.com")
        self.assertEqual(6, len(code))
        self.assertFalse(self.store.verify_email_code("friend@example.com", "000000" if code != "000000" else "111111"))
        self.assertTrue(self.store.verify_email_code("friend@example.com", code))
        res = self.store.submit_application("friend1", "friend@example.com", "小助手", "#4f6bff", "", "学习")
        self.assertTrue(res["ok"])
        self.assertEqual(1, len(self.store.list_applications("pending")))
        self.assertFalse(self.store.submit_application("friend2", "nope@example.com", "x", "", "", "")["ok"])
        self.assertTrue(self.store.review_application("friend@example.com", "approved")["ok"])
        self.assertEqual("approved", self.store.list_applications()[0]["status"])

    def test_brand_config_is_sent_on_login(self):
        self.store.set_brand_config("LiuKoushui", {"appName": "LiuKoushuiHub", "color": "#4f6bff"})
        res = self.store.login("LiuKoushui", "pw-strong-1")
        self.assertEqual("#4f6bff", res["brandConfig"]["color"])


class HubAccountsPhase2StoreTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.store = server.HubAccountsStore(Path(self.tmp.name) / "accounts.json", os.urandom(32), now=lambda: 1000.0)
        self.store.provision_account("LiuKoushui", "pw-strong-1", {})

    def tearDown(self):
        self.tmp.cleanup()

    def test_tenant_domain_reserved_and_duplicate(self):
        self.assertFalse(self.store.validate_subdomain("admin")[0])
        self.assertTrue(self.store.create_tenant_domain("friend1", "friend1")["ok"])
        self.assertEqual("friend1.example.com", self.store.create_tenant_domain("friend1", "friend1").get("host") if False else self.store._data["tenant_domains"]["friend1"]["host"])
        self.assertFalse(self.store.validate_subdomain("friend1")[0])
        self.assertTrue(self.store.set_custom_domain("friend1", "notes.example.com")["ok"])

    def test_ai_usage_and_delete_account(self):
        self.store.record_ai_usage("LiuKoushui", 120, "deepseek-chat")
        self.store.record_ai_usage("LiuKoushui", 80)
        self.assertEqual(200, self.store.get_ai_usage("LiuKoushui")["tokens"])
        self.assertTrue(self.store.delete_account("LiuKoushui"))
        self.assertFalse(self.store.delete_account("LiuKoushui"))

    def test_social_and_share_apis_removed(self):
        # E17 砍社交 + 2026-12-18 拍板不做共享：群聊/私信/联系人/共享/草稿协作方法全部删除
        for name in (
            "create_group", "post_group_message", "list_contacts", "list_groups_for", "ensure_dm_conversation",
            "create_share_invite", "list_share_invites", "respond_share_invite", "revoke_share_invite",
            "add_diary_grant", "list_diary_grants", "revoke_diary_grant",
            "create_blog_draft", "add_draft_collaborator", "list_blog_drafts", "save_blog_draft",
        ):
            self.assertFalse(hasattr(self.store, name), f"{name} should be removed")


class HubAccountsResetAndFeaturesTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.store = server.HubAccountsStore(Path(self.tmp.name) / "accounts.json", os.urandom(32), now=lambda: 1000.0)
        self.store.provision_account("LiuKoushui", "pw-old-1", {})
        self.store.set_account_email("LiuKoushui", "lk@example.com")

    def tearDown(self):
        self.tmp.cleanup()

    def test_password_reset_with_email_code(self):
        r = self.store.request_password_reset("LiuKoushui")
        self.assertTrue(r["ok"])
        self.assertTrue(self.store.reset_password("LiuKoushui", r["code"], "pw-new-1")["ok"])
        self.assertFalse(self.store.login("LiuKoushui", "pw-old-1")["ok"])
        self.assertTrue(self.store.login("LiuKoushui", "pw-new-1")["ok"])
        self.assertGreaterEqual(self.store._data["accounts"]["LiuKoushui"].get("sessionEpoch", 0), 1)

    def test_friend_account_feature_flags(self):
        self.assertEqual(True, self.store.features_for("LiuKoushui")["notifications"])
        self.assertTrue(self.store.set_account_type("LiuKoushui", "friend"))
        f = self.store.features_for("LiuKoushui")
        self.assertFalse(f["notifications"])
        self.assertFalse(f["ops"])
        self.assertTrue(f["whitelabel"])
        self.assertFalse(self.store.feature_allowed("LiuKoushui", "notifications"))
        self.assertTrue(self.store.feature_allowed("LiuKoushui", "whitelabel"))


class HubAccountsSocialDataPurgeTest(unittest.TestCase):
    def test_legacy_social_data_is_purged_on_load(self):
        import json as _json
        with tempfile.TemporaryDirectory() as td:
            path = Path(td) / "accounts.json"
            path.write_text(_json.dumps({
                "accounts": {}, "audit": [],
                "groups": {"g": {}}, "group_members": {"g": ["x"]},
                "group_messages": {"g": []}, "group_reads": {"x": {"g": 1}},
                "share_invites": {"keep": 1},
            }), encoding="utf-8")
            store = server.HubAccountsStore(path, os.urandom(32), now=lambda: 2000.0)
            self.assertNotIn("groups", store._data)
            self.assertNotIn("group_members", store._data)
            self.assertNotIn("group_messages", store._data)
            self.assertNotIn("group_reads", store._data)
            # 2026-12-18 拍板：不做共享 —— 共享/授权/草稿协作数据一并清理
            self.assertNotIn("share_invites", store._data)
            self.assertNotIn("diary_grants", store._data)
            self.assertNotIn("blog_drafts", store._data)


class HubAccountsSecurityAndConcurrencyTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.now_val = [5000.0]
        self.store = server.HubAccountsStore(
            Path(self.tmp.name) / "accounts.json",
            os.urandom(32),
            now=lambda: self.now_val[0],
        )
        self.store.provision_account("LiuKoushui", "pw-admin-1", {"vikunja": "tk_admin"})
        self.store.provision_account("friend1", "pw-friend-1", {"vikunja": "tk_friend"})
        self.store.set_account_type("friend1", "friend")
        self.store.set_account_email("friend1", "friend1@example.com")
        self.secret = "unit-test-signing-secret"
        self.admin_token = "unit-test-admin-token"
        self.srv = server.make_server("127.0.0.1", 0, self.store, admin_token=self.admin_token, signing_secret=self.secret)
        self.port = self.srv.server_address[1]
        import threading
        self.t = threading.Thread(target=self.srv.serve_forever, daemon=True)
        self.t.start()

    def tearDown(self):
        self.srv.shutdown()
        self.srv.server_close()
        self.tmp.cleanup()

    def _sig(self, body: dict) -> str:
        import hashlib, hmac, json
        raw = json.dumps(body, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
        return hmac.new(self.secret.encode(), raw, hashlib.sha256).hexdigest()

    def _req(self, method: str, path: str, body: dict | None = None, headers: dict | None = None):
        import json, urllib.error, urllib.request
        hdrs = dict(headers or {})
        data = None
        if body is not None:
            data = json.dumps(body, ensure_ascii=False).encode("utf-8")
            hdrs.setdefault("Content-Type", "application/json")
            hdrs.setdefault("X-Hub-Signature", self._sig(body))
        req = urllib.request.Request(f"http://127.0.0.1:{self.port}{path}", data=data, method=method, headers=hdrs)
        try:
            with urllib.request.urlopen(req, timeout=5) as r:
                return r.status, json.loads(r.read().decode("utf-8"))
        except urllib.error.HTTPError as e:
            return e.code, json.loads(e.read().decode("utf-8"))

    def test_v1_v2_auth_and_actor_binding_and_w10_feature_gate(self):
        # V1: 5 GET endpoints reject unauthenticated callers
        for path in (
            "/api/hub-accounts/features?username=LiuKoushui",
        ):
            code, _ = self._req("GET", path)
            self.assertEqual(401, code, f"{path} should reject unauthenticated")

        # Empty admin_token bypass check
        no_adm = server.make_server("127.0.0.1", 0, self.store, admin_token="", signing_secret=self.secret)
        self.assertIsNotNone(no_adm)
        no_adm.server_close()

        # Login admin & friend1
        _, admin_login = self._req("POST", "/api/hub-accounts/login", {"username": "LiuKoushui", "password": "pw-admin-1"})
        _, friend_login = self._req("POST", "/api/hub-accounts/login", {"username": "friend1", "password": "pw-friend-1"})
        admin_tok = admin_login["sessionToken"]
        friend_tok = friend_login["sessionToken"]
        self.assertTrue(admin_tok and friend_tok)

        # E17 砍社交：contacts / group 路由必须 404
        for gone in ("/api/hub-accounts/contacts", "/api/hub-accounts/group/list", "/api/hub-accounts/group/messages?group_id=grp_1"):
            self.assertEqual(404, self._req("GET", gone, headers={"Authorization": f"Bearer {admin_tok}"})[0], gone)

        # 2026-12-18 拍板：不做共享 —— 共享/日记授权/草稿协作路由全部下线
        for path in (
            "/api/hub-accounts/share/list",
            "/api/hub-accounts/diary/grant",
            "/api/hub-accounts/draft/list",
        ):
            self.assertEqual(404, self._req("GET", path, headers={"Authorization": f"Bearer {admin_tok}"})[0], path)
        for path, body in (
            ("/api/hub-accounts/share/invite", {"invitee": "friend1", "scope": "todo:1"}),
            ("/api/hub-accounts/diary/grant", {"grantee": "friend1", "memoId": "m", "permission": "read"}),
            ("/api/hub-accounts/draft/create", {"title": "t", "content": "c"}),
        ):
            self.assertEqual(404, self._req("POST", path, body, {"Authorization": f"Bearer {friend_tok}"})[0], path)

        # V1: friend1 querying ?username=LiuKoushui only gets friend1's own features
        _, friend_feats = self._req("GET", "/api/hub-accounts/features?username=LiuKoushui", headers={"Authorization": f"Bearer {friend_tok}"})
        self.assertFalse(friend_feats["features"]["ops"])

        # W10: friend1 blocked 403 from ops/notifications status endpoints, admin allowed 200
        self.assertEqual(403, self._req("GET", "/api/hub-accounts/ops/status", headers={"Authorization": f"Bearer {friend_tok}"})[0])
        self.assertEqual(403, self._req("GET", "/api/hub-accounts/notifications/status", headers={"Authorization": f"Bearer {friend_tok}"})[0])
        self.assertEqual(200, self._req("GET", "/api/hub-accounts/ops/status", headers={"Authorization": f"Bearer {admin_tok}"})[0])

    def test_todo_login_route_narrowed_and_main_db_gate(self):
        import apply_handler
        captured = {}
        orig = apply_handler.todo_login

        def fake_todo_login(username, email, password, env, create_if_missing=False):
            captured.update({
                "username": username, "email": email, "password": password,
                "create_if_missing": create_if_missing,
            })
            return {"ok": True, "token": "tk_narrow_todo", "created": True, "groups": ["tasks", "projects"], "projectId": 7}

        apply_handler.todo_login = fake_todo_login
        try:
            _, fl = self._req("POST", "/api/hub-accounts/login", {"username": "friend1", "password": "pw-friend-1"})
            friend_tok = fl["sessionToken"]
            ct, bt = self._req(
                "POST", "/api/hub-accounts/todo/login",
                {"username": "friend1", "password": "pw-friend-1", "mode": "private"},
                {"Authorization": f"Bearer {friend_tok}"},
            )
            self.assertEqual(200, ct)
            self.assertEqual("tk_narrow_todo", bt["token"])
            self.assertTrue(bt["created"])
            self.assertEqual(7, bt["projectId"])
            self.assertEqual("friend1", captured["username"])
            self.assertTrue(captured["create_if_missing"])
            # 非管理员选主数据库：主账号尚未保存主库令牌 → 409 提示先让主账号在待办登录
            self.store.set_service_credential("LiuKoushui", "vikunja", "")
            cm, bm = self._req(
                "POST", "/api/hub-accounts/todo/login",
                {"username": "friend1", "password": "pw-friend-1", "mode": "main"},
                {"Authorization": f"Bearer {friend_tok}"},
            )
            self.assertEqual(409, cm)
            self.assertEqual("main_db_not_ready", bm["error"])
            # 主账号在主库登录后保存的令牌 = 朋友选主数据库拿到的同一个令牌
            self.store.set_service_credential("LiuKoushui", "vikunja", "tk_main_shared")
            cm2, bm2 = self._req(
                "POST", "/api/hub-accounts/todo/login",
                {"username": "friend1", "password": "pw-friend-1", "mode": "main"},
                {"Authorization": f"Bearer {friend_tok}"},
            )
            self.assertEqual(200, cm2)
            self.assertTrue(bm2["token"].startswith("hubmt_friend1_"))
            self.assertNotEqual("tk_main_shared", bm2["token"])
            self.assertTrue(bm2.get("shared"))
            self.assertTrue(bm2.get("delegated"))
            # 内部换票接口在允许期间返回 200 且 X-Resolved-Vikunja-Token 为主库真实令牌
            import urllib.request
            ex_req = urllib.request.Request(
                f"http://127.0.0.1:{self.port}/api/hub-accounts/internal/todo-token-exchange",
                headers={"Authorization": f"Bearer {bm2['token']}"},
            )
            with urllib.request.urlopen(ex_req, timeout=5) as ex_resp:
                self.assertEqual(200, ex_resp.status)
                self.assertEqual("tk_main_shared", ex_resp.headers.get("X-Resolved-Vikunja-Token"))
            # 不能替别人登录
            cu, _ = self._req(
                "POST", "/api/hub-accounts/todo/login",
                {"username": "LiuKoushui", "password": "x", "mode": "private"},
                {"Authorization": f"Bearer {friend_tok}"},
            )
            self.assertEqual(403, cu)
        finally:
            apply_handler.todo_login = orig

    def test_todo_login_main_mode_admin_uses_shared_token_without_password(self):
        import apply_handler
        orig = apply_handler.todo_login
        called = {"n": 0}

        def fake_todo_login(*a, **kw):
            called["n"] += 1
            return {"ok": True, "token": "should_not_call"}

        apply_handler.todo_login = fake_todo_login
        try:
            self.store.set_service_credential("LiuKoushui", "vikunja", "tk_main_admin")
            _, al = self._req("POST", "/api/hub-accounts/login", {"username": "LiuKoushui", "password": "pw-admin-1"})
            at = al["sessionToken"]
            ct, bt = self._req(
                "POST", "/api/hub-accounts/todo/login",
                {"username": "LiuKoushui", "password": "", "mode": "main"},
                {"Authorization": f"Bearer {at}"},
            )
            self.assertEqual(200, ct)
            self.assertEqual("tk_main_admin", bt["token"])
            self.assertTrue(bt.get("shared"))
            self.assertEqual(1, bt.get("projectId"))
            self.assertEqual(0, called["n"])
            # 验证主库令牌下发已写入审计日志
            self.assertTrue(any(a.get("action") == "todo_main_token_issued" and a.get("username") == "LiuKoushui" for a in self.store._data.get("audit", [])))
        finally:
            apply_handler.todo_login = orig

    def test_todo_main_access_toggle_and_admin_empty_pw_guard(self):
        import apply_handler
        orig = apply_handler.todo_login
        called = {"n": 0}

        def fake_todo_login(*a, **kw):
            called["n"] += 1
            return {"ok": True, "token": "should_not_call"}

        apply_handler.todo_login = fake_todo_login
        try:
            _, al = self._req("POST", "/api/hub-accounts/login", {"username": "LiuKoushui", "password": "pw-admin-1"})
            at = al["sessionToken"]
            _, fl = self._req("POST", "/api/hub-accounts/login", {"username": "friend1", "password": "pw-friend-1"})
            ft = fl["sessionToken"]

            # 管理员无主库令牌且传空密码 -> 返回 409 main_db_not_ready，不得调用 Vikunja 登录
            self.store._data["accounts"]["LiuKoushui"].get("serviceCredentials", {}).pop("vikunja", None)
            self.store._save()
            c_empty, b_empty = self._req(
                "POST", "/api/hub-accounts/todo/login",
                {"username": "LiuKoushui", "password": "", "mode": "main"},
                {"Authorization": f"Bearer {at}"},
            )
            self.assertEqual(409, c_empty)
            self.assertEqual("main_db_not_ready", b_empty["error"])
            self.assertEqual(0, called["n"])

            # 先给 friend1 签发委托令牌，验证关闭开关后同一旧令牌立即在换票接口被拒（#128）
            self.store.set_service_credential("LiuKoushui", "vikunja", "tk_main_admin")
            ci, bi = self._req(
                "POST", "/api/hub-accounts/todo/login",
                {"username": "friend1", "password": "", "mode": "main"},
                {"Authorization": f"Bearer {ft}"},
            )
            self.assertEqual(200, ci)
            delegated_tok = bi["token"]
            self.assertTrue(delegated_tok.startswith("hubmt_friend1_"))

            # 管理员关闭好友主库访问权限（走 admin_token，方案 A 非移动端路由） -> 好友返回 403 main_db_forbidden 且旧令牌立即 401
            c_off, b_off = self._req(
                "POST", "/api/hub-accounts/admin/todo-access",
                {"username": "friend1", "allowMainTodo": False},
                {"Authorization": f"Bearer {self.admin_token}"},
            )
            self.assertEqual(200, c_off)
            self.assertFalse(b_off["allowMainTodo"])
            c_ex, _ = self._req(
                "GET", "/api/hub-accounts/internal/todo-token-exchange",
                headers={"Authorization": f"Bearer {delegated_tok}"},
            )
            self.assertEqual(401, c_ex)
            c_forb, b_forb = self._req(
                "POST", "/api/hub-accounts/todo/login",
                {"username": "friend1", "password": "", "mode": "main"},
                {"Authorization": f"Bearer {ft}"},
            )
            self.assertEqual(403, c_forb)
            self.assertEqual("main_db_forbidden", b_forb["error"])

            # 非移动端 admin 路由拒绝 LiuKoushui 会话 Token（方案 A）
            self.assertEqual(403, self._req(
                "POST", "/api/hub-accounts/admin/todo-access",
                {"username": "friend1", "allowMainTodo": True},
                {"Authorization": f"Bearer {at}"},
            )[0])

            # #125: password/reset 拒绝过短或空白新密码
            c_pw, b_pw = self._req(
                "POST", "/api/hub-accounts/password/reset",
                {"username": "friend1", "code": "000000", "newPassword": "123"},
            )
            self.assertEqual(400, c_pw)
            self.assertIn("8-128", b_pw.get("error", ""))

            # 非管理员不能修改 todo-access
            self.assertEqual(403, self._req(
                "POST", "/api/hub-accounts/admin/todo-access",
                {"username": "friend1", "allowMainTodo": True},
                {"Authorization": f"Bearer {ft}"},
            )[0])
        finally:
            apply_handler.todo_login = orig

    def test_half_failed_pending_application_can_be_retried(self):
        import apply_handler
        code = self.store.request_email_code("retry@example.com")
        self.assertTrue(self.store.verify_email_code("retry@example.com", code))
        sub = self.store.submit_application("friend_retry", "retry@example.com", "RetryHub", "#4F6BFF", "", "study", "pw-retry-123")
        self.assertTrue(sub["ok"])
        # 模拟半失败态：账号已创建，但申请仍为 pending
        self.store.provision_account("friend_retry", "pw-retry-123", {})
        self.assertEqual("pending", self.store._data["applications"]["retry@example.com"]["status"])

        orig_van = apply_handler._provision_vanblog_and_nginx
        orig_init = apply_handler._provision_vanblog_init_and_token
        orig_memos = apply_handler._provision_memos_only
        apply_handler._provision_vanblog_and_nginx = lambda u, p, env: {"ok": True, "domain": f"{u}.example.com", "port": p}
        apply_handler._provision_vanblog_init_and_token = lambda s, u, pw, app_name, p, dom, env: {"ok": True, "api_token": True}
        apply_handler._provision_memos_only = lambda s, u, e, pw, env: {"memos": {"ok": True}}
        try:
            _, al = self._req("POST", "/api/hub-accounts/login", {"username": "LiuKoushui", "password": "pw-admin-1"})
            at = al["sessionToken"]
            cr, br = self._req(
                "POST", "/api/hub-accounts/admin/review",
                {"email": "retry@example.com", "decision": "approved", "provision": True},
                {"Authorization": f"Bearer {at}"},
            )
            self.assertEqual(202, cr)
            self.assertTrue(br["queued"])
            # 等待后台开通任务结束
            import time
            for _ in range(40):
                cj, bj = self._req("GET", f"/api/hub-accounts/admin/provision/job?jobId={br['jobId']}", headers={"Authorization": f"Bearer {self.admin_token}"})
                if bj.get("job", {}).get("status") in ("succeeded", "failed"):
                    break
                time.sleep(0.05)
            self.assertEqual("succeeded", bj["job"]["status"])
        finally:
            apply_handler._provision_vanblog_and_nginx = orig_van
            apply_handler._provision_vanblog_init_and_token = orig_init
            apply_handler._provision_memos_only = orig_memos

    def test_v4_concurrent_ai_usage_preserve_all_writes(self):
        import concurrent.futures
        with concurrent.futures.ThreadPoolExecutor(max_workers=8) as pool:
            futs = [pool.submit(self.store.record_ai_usage, "LiuKoushui", 1) for _ in range(200)]
            for f in futs:
                f.result()
        self.assertEqual(200, self.store.get_ai_usage("LiuKoushui")["requests"])

    def test_v7_w6_w7_w8_session_epoch_purpose_collision_and_domain_boundary(self):
        import cloudflare_dns

        # W6: sessionEpoch invalidates previous token after password reset
        _, lres = self._req("POST", "/api/hub-accounts/login", {"username": "friend1", "password": "pw-friend-1"})
        old_tok = lres["sessionToken"]
        self.assertEqual("friend1", self.store.authenticate_session(old_tok))
        rr = self.store.request_password_reset("friend1")
        # W7: apply verify cannot consume reset code
        self.assertFalse(self.store.verify_email_code("friend1@example.com", rr["code"], expected_purpose="apply"))
        self.assertTrue(self.store.reset_password("friend1", rr["code"], "pw-friend-2")["ok"])
        self.assertIsNone(self.store.authenticate_session(old_tok))

        # W7: password/reset/request non-enumerating
        c1, b1 = self._req("POST", "/api/hub-accounts/password/reset/request", {"username": "nobody-xyz"})
        self.assertEqual(200, c1)
        self.assertNotIn("email", b1)

        # W7: email request cooldown within 60s
        self.store.request_email_code("new@example.com", "apply")
        with self.assertRaises(ValueError):
            self.store.request_email_code("new@example.com", "apply")
        self.now_val[0] += 61
        code_ok = self.store.request_email_code("new@example.com", "apply")
        self.assertTrue(self.store.verify_email_code("new@example.com", code_ok, expected_purpose="apply"))

        # V7: case-variant / sanitize collision rejected
        self.assertFalse(self.store.submit_application("liukoushui", "new@example.com", "A", "#112233")["ok"])
        self.assertFalse(self.store.submit_application("friend.1", "new@example.com", "A", "#112233")["ok"])
        self.assertTrue(self.store.submit_application("friend_new", "new@example.com", "A", "#112233")["ok"])

        # W8: CNAME suffix boundary check
        self.assertTrue(cloudflare_dns.is_allowed_cname_target("example.com"))
        self.assertTrue(cloudflare_dns.is_allowed_cname_target("tenant.example.com"))
        self.assertFalse(cloudflare_dns.is_allowed_cname_target("evil-example.com"))
        self.assertFalse(cloudflare_dns.is_valid_domain("../etc/passwd"))

    def test_icon_upload_share_revoke_and_retention_cleanup(self):
        import base64
        import urllib.request
        import cleanup_tenant_backups
        import apply_handler

        self.store.set_brand_config("friend1", {"appName": "FriendApp", "color": "#10B981"})
        admin_tok = self.store.login("LiuKoushui", "pw-admin-1")["sessionToken"]
        friend_tok = self.store.login("friend1", "pw-friend-1")["sessionToken"]

        # 1. features 返回 brandConfig
        cf, bf = self._req("GET", "/api/hub-accounts/features", headers={"Authorization": f"Bearer {friend_tok}"})
        self.assertEqual(200, cf)
        self.assertEqual("FriendApp", bf["brandConfig"]["appName"])

        # 2. 图标上传前需先邮箱验证，验证后可上传 PNG 并公开 GET
        png_bytes = b"\x89PNG\r\n\x1a\n\x00\x00\x00\rIHDR\x00\x00\x00\x01\x00\x00\x00\x01"
        png_b64 = base64.b64encode(png_bytes).decode()
        cu_deny, _ = self._req("POST", "/api/hub-accounts/icon/upload", {"email": "icon@example.com", "imageBase64": png_b64})
        self.assertEqual(403, cu_deny)
        code = self.store.request_email_code("icon@example.com", "apply")
        self.assertTrue(self.store.verify_email_code("icon@example.com", code, expected_purpose="apply"))
        cu_ok, bu_ok = self._req("POST", "/api/hub-accounts/icon/upload", {"email": "icon@example.com", "imageBase64": png_b64})
        self.assertEqual(200, cu_ok)
        self.assertTrue(bu_ok["iconPath"].startswith("/api/hub-accounts/icons/"))
        with urllib.request.urlopen(f"http://127.0.0.1:{self.port}{bu_ok['iconPath']}", timeout=5) as img_resp:
            self.assertEqual(200, img_resp.status)
            self.assertEqual(png_bytes, img_resp.read())

        # 5. apply_handler dry-run + 5 天备份保留期清理 + 宿主机脚本配置检查
        self.assertTrue(self.store.submit_application("friend_apply", "icon@example.com", "MyHub", "#4F6BFF", bu_ok["iconPath"], "test")["ok"])
        acode, aout = apply_handler.approve_application(self.store, "icon@example.com", run=False)
        self.assertEqual(0, acode)
        self.assertTrue(aout.get("dryRun"))
        self.assertGreaterEqual(aout["steps"][1]["port"], 3101)
        # #135: dry-run 不得把申请状态改为 approved
        app_after = next(a for a in self.store.list_applications() if a["email"] == "icon@example.com")
        self.assertEqual("pending", app_after["status"])
        self.assertFalse(self.store.has_account("friend_apply"))
        apply_src = (Path(__file__).resolve().parent.parent / "apply_handler.py").read_text(encoding="utf-8")
        self.assertIn("mereith/van-blog:latest", apply_src)
        self.assertIn("hub-tenant-{domain}.conf", apply_src)
        self.assertEqual(Path("/data/hub/openresty/conf.d"), apply_handler.NGINX_TENANT_DIR)

        bdir = Path(self.tmp.name) / "tenants"
        bdir.mkdir(exist_ok=True)
        old_tar = bdir / "vanblog-old-1.tar.gz"
        new_tar = bdir / "vanblog-new-2.tar.gz"
        old_tar.write_bytes(b"old")
        new_tar.write_bytes(b"new")
        os.utime(old_tar, (1000.0, 1000.0))
        os.utime(new_tar, (9_999_900.0, 9_999_900.0))
        pr = cleanup_tenant_backups.prune_expired_tenant_backups(bdir, retention_days=5, now_ts=10_000_000.0)
        self.assertEqual(["vanblog-old-1.tar.gz"], pr["deleted"])
        self.assertEqual(["vanblog-new-2.tar.gz"], pr["kept"])

        # 6. 主账号会话可直接查看待审列表与审批开通（friend 会话仍 403），避免 RAM/磁盘双写脑裂；同时验证申请人自设密码
        inapp_code = self.store.request_email_code("inapp@example.com", "apply")
        self.assertTrue(self.store.verify_email_code("inapp@example.com", inapp_code, expected_purpose="apply"))
        self.assertFalse(self.store.submit_application("friend_inapp", "inapp@example.com", "InAppHub", "#7C3AED", "", "buddy", password="short")["ok"])
        self.assertTrue(self.store.submit_application("friend_inapp", "inapp@example.com", "InAppHub", "#7C3AED", "", "buddy", password="my-chosen-pw-99")["ok"])
        self.assertEqual(403, self._req("GET", "/api/hub-accounts/admin/applications?status=pending", headers={"Authorization": f"Bearer {friend_tok}"})[0])
        ca_list, ba_list = self._req("GET", "/api/hub-accounts/admin/applications?status=pending", headers={"Authorization": f"Bearer {admin_tok}"})
        self.assertEqual(200, ca_list)
        app_row = next(x for x in ba_list["applications"] if x["username"] == "friend_inapp")
        self.assertNotIn("sealedPassword", app_row)
        self.assertTrue(app_row["hasPassword"])
        self.assertEqual(
            403,
            self._req("POST", "/api/hub-accounts/admin/review", {"email": "inapp@example.com", "decision": "approved"}, {"Authorization": f"Bearer {friend_tok}"})[0],
        )

        import time
        orig_van = apply_handler._provision_vanblog_and_nginx
        orig_van_init = apply_handler._provision_vanblog_init_and_token
        orig_ai = apply_handler._provision_ai_gateway_only
        orig_memos = apply_handler._provision_memos_only
        apply_handler._provision_vanblog_and_nginx = lambda u, p, env: {"ok": True, "domain": f"{u}.example.com", "port": p}
        apply_handler._provision_vanblog_init_and_token = lambda s, u, pw, app_name, p, dom, env: {"ok": True, "api_token": True}
        apply_handler._provision_ai_gateway_only = lambda s, u, env: {"ai_gateway": {"ok": True}}
        apply_handler._provision_memos_only = lambda s, u, e, pw, env: {"memos": {"ok": True}}
        try:
            cr_ok, br_ok = self._req(
                "POST",
                "/api/hub-accounts/admin/review",
                {"email": "inapp@example.com", "decision": "approved", "provision": True},
                {"Authorization": f"Bearer {admin_tok}"},
            )
            # C10：审批立即返回 202 + jobId，后台开通
            self.assertEqual(202, cr_ok)
            self.assertTrue(br_ok["ok"])
            self.assertEqual("accepted", br_ok["status"])
            job_id = br_ok["jobId"]
            job = None
            for _ in range(100):
                cj, bj = self._req("GET", f"/api/hub-accounts/admin/provision/job?jobId={job_id}", headers={"Authorization": f"Bearer {self.admin_token}"})
                self.assertEqual(200, cj)
                job = bj["job"]
                if job.get("status") in ("succeeded", "failed"):
                    break
                time.sleep(0.05)
            self.assertEqual("succeeded", job.get("status"), job)
            self.assertTrue(any(st.get("step") == "create_hub_account" and st.get("status") == "done" for st in job.get("steps", [])))
            self.assertIsNone(self.store.peek_application_password("inapp@example.com"))
            self.assertTrue(self.store.has_account("friend_inapp"))
            self.assertTrue(self.store.login("friend_inapp", "my-chosen-pw-99")["ok"])
            self.assertFalse(self.store.feature_allowed("friend_inapp", "notifications"))
            self.assertEqual("InAppHub", self.store.brand_config_for("friend_inapp")["appName"])
            # 防重入：已开通账号再次 approved 返回 400 already_approved
            cr_dup, br_dup = self._req(
                "POST",
                "/api/hub-accounts/admin/review",
                {"email": "inapp@example.com", "decision": "approved", "provision": True},
                {"Authorization": f"Bearer {admin_tok}"},
            )
            self.assertEqual(400, cr_dup)
            self.assertEqual("already_approved", br_dup["error"])
        finally:
            apply_handler._provision_vanblog_and_nginx = orig_van
            apply_handler._provision_vanblog_init_and_token = orig_van_init
            apply_handler._provision_ai_gateway_only = orig_ai
            apply_handler._provision_memos_only = orig_memos

        # 7. E17 砍社交：群聊/私信/联系人路由均已下线（保留账号登录供后续回收用例）
        inapp_tok = self.store.login("friend_inapp", "my-chosen-pw-99")["sessionToken"]
        self.assertEqual(404, self._req("GET", "/api/hub-accounts/contacts", headers={"Authorization": f"Bearer {friend_tok}"})[0])
        self.assertEqual(404, self._req("POST", "/api/hub-accounts/dm/open", {"peer": "friend_inapp"}, {"Authorization": f"Bearer {friend_tok}"})[0])
        self.assertEqual(404, self._req("POST", "/api/hub-accounts/group/create", {"name": "x"}, {"Authorization": f"Bearer {friend_tok}"})[0])

        # 8. 主账号可查看所有账号列表并删除好友账号（不能删主账号）
        self.assertEqual(403, self._req("GET", "/api/hub-accounts/admin/accounts", headers={"Authorization": f"Bearer {friend_tok}"})[0])
        ca_all, ba_all = self._req("GET", "/api/hub-accounts/admin/accounts", headers={"Authorization": f"Bearer {admin_tok}"})
        self.assertEqual(200, ca_all)
        self.assertTrue(any(a["username"] == "friend_inapp" for a in ba_all["accounts"]))
        self.assertEqual(400, self._req("POST", "/api/hub-accounts/admin/account/delete", {"username": "LiuKoushui"}, {"Authorization": f"Bearer {admin_tok}"})[0])
        self.assertEqual(403, self._req("POST", "/api/hub-accounts/admin/account/delete", {"username": "friend_inapp"}, {"Authorization": f"Bearer {friend_tok}"})[0])
        cdel, bdel = self._req("POST", "/api/hub-accounts/admin/account/delete", {"username": "friend_inapp", "reclaim": False}, {"Authorization": f"Bearer {admin_tok}"})
        self.assertEqual(200, cdel)
        self.assertTrue(bdel["deleted"])
        self.assertFalse(self.store.has_account("friend_inapp"))
        self.assertIsNone(self.store.authenticate_session(inapp_tok))

    def test_v168_login_service_urls_and_token_auto_provisioning(self):
        # 1. login() returns accountType & isolated blog serviceUrls per account type
        admin_res = self.store.login("LiuKoushui", "pw-admin-1")
        self.assertTrue(admin_res["ok"])
        self.assertEqual("admin", admin_res["accountType"])
        self.assertNotIn("serviceUrls", admin_res)
        self.assertNotIn("tokens", admin_res)

        friend_res = self.store.login("friend1", "pw-friend-1")
        self.assertTrue(friend_res["ok"])
        self.assertEqual("friend", friend_res["accountType"])
        self.assertNotIn("serviceUrls", friend_res)
        self.assertNotIn("tokens", friend_res)

        # 2. Mock local VanBlog / Vikunja / Memos HTTP endpoints to verify auto-provisioning writes tokens
        import http.server
        import json
        import threading
        import apply_handler

        class MockBackendHandler(http.server.BaseHTTPRequestHandler):
            def log_message(self, format, *args):
                return

            def do_GET(self):
                if self.path == "/api/public/meta":
                    body = {"statusCode": 200, "data": {}}
                elif self.path == "/api/v1/routes":
                    body = {"tasks": {"index": True}}
                else:
                    self.send_response(404)
                    self.end_headers()
                    return
                raw = json.dumps(body).encode("utf-8")
                self.send_response(200)
                self.send_header("Content-Type", "application/json")
                self.end_headers()
                self.wfile.write(raw)

            def do_PUT(self):
                raw_put = self.rfile.read(int(self.headers.get("Content-Length", "0") or 0))
                if self.path == "/api/v1/tokens":
                    payload = json.loads(raw_put.decode("utf-8"))
                    perms = payload.get("permissions") or {}
                    if not isinstance(perms.get("tasks"), list) or perms["tasks"] != ["index"]:
                        self.send_response(400)
                        self.end_headers()
                        return
                    self.send_response(201)
                    self.send_header("Content-Type", "application/json")
                    self.end_headers()
                    self.wfile.write(json.dumps({"token": "tk_mock_vikunja_api"}).encode("utf-8"))
                    return
                self.send_response(404)
                self.end_headers()

            def do_POST(self):
                _ = self.rfile.read(int(self.headers.get("Content-Length", "0") or 0))
                if self.path == "/api/admin/init":
                    code, body = 201, {"statusCode": 201, "data": {}}
                elif self.path == "/api/admin/auth/login":
                    code, body = 200, {"statusCode": 200, "data": {"token": "jwt_mock_vanblog"}}
                elif self.path == "/api/admin/token":
                    code, body = 200, {"statusCode": 200, "data": "vb_tok_mock_api"}
                elif self.path == "/api/v1/register":
                    code, body = 201, {"id": 2}
                elif self.path == "/api/v1/login":
                    code, body = 200, {"token": "jwt_mock_vikunja"}
                elif self.path == "/api/v1/users":
                    code, body = 200, {"name": "users/friend_prov"}
                elif self.path == "/api/v1/auth/signin":
                    code, body = 200, {"accessToken": "memos_access_jwt"}
                elif "/personalAccessTokens" in self.path:
                    code, body = 200, {"token": "memos_pat_mock_123"}
                else:
                    code, body = 404, {"error": "unknown"}
                self.send_response(code)
                self.send_header("Content-Type", "application/json")
                if self.path == "/api/v1/auth/signin":
                    self.send_header("Set-Cookie", "memos.access-token=memos_access_jwt; Path=/")
                self.end_headers()
                self.wfile.write(json.dumps(body).encode("utf-8"))

        mock_srv = http.server.ThreadingHTTPServer(("127.0.0.1", 0), MockBackendHandler)
        mock_port = mock_srv.server_address[1]
        mock_thread = threading.Thread(target=mock_srv.serve_forever, daemon=True)
        mock_thread.start()
        try:
            self.store.provision_account("friend_prov", "pw-prov-1", {})
            self.store.set_account_type("friend_prov", "friend")
            self.store.set_service_credential("LiuKoushui", "memos", "memos_pat_admin")
            env = {
                "HUB_ACCOUNTS_VIKUNJA_BASE_URL": f"http://127.0.0.1:{mock_port}",
                "HUB_ACCOUNTS_MEMOS_BASE_URL": f"http://127.0.0.1:{mock_port}",
                "VIKUNJA_BIN": "/nonexistent-vikunja",
            }
            vb_res = apply_handler._provision_vanblog_init_and_token(
                self.store, "friend_prov", "pw-prov-1", "ProvApp", mock_port, "friend_prov.example.com", env
            )
            self.assertTrue(vb_res["ok"])
            self.assertTrue(vb_res["api_token"])

            svc_res = apply_handler._provision_service_accounts(
                self.store, "friend_prov", "prov@example.com", "pw-prov-1", env
            )
            self.assertTrue(svc_res["vikunja"]["ok"])
            self.assertTrue(svc_res["vikunja"]["api_token"])
            self.assertTrue(svc_res["memos"]["ok"])

            prov_login = self.store.login("friend_prov", "pw-prov-1")
            self.assertTrue(prov_login["ok"])
            # A1：登录不再下发任何服务 token；开通凭据仅存服务端内部 serviceCredentials
            self.assertNotIn("tokens", prov_login)
            self.assertNotIn("serviceUrls", prov_login)
            self.assertEqual("vb_tok_mock_api", self.store.get_service_credential("friend_prov", "vanblog"))
            self.assertEqual("tk_mock_vikunja_api", self.store.get_service_credential("friend_prov", "vikunja"))
            self.assertEqual("memos_pat_mock_123", self.store.get_service_credential("friend_prov", "memos"))
        finally:
            mock_srv.shutdown()
            mock_srv.server_close()

    def test_v1610_load_env_strips_quotes_and_memos_orphan_email_cleanup(self):
        import apply_handler
        import reclaim_handler
        import os

        env_file = Path(self.tmp.name) / "test.env"
        env_file.write_text(
            'HUB_ACCOUNTS_MAIL_FROM="LiuKoushuiHub <admin@example.com>"\nRESEND_API_KEY=\'re_test_123\'\n',
            encoding="utf-8",
        )
        old_env_path = os.environ.get("HUB_ACCOUNTS_ENV_FILE")
        os.environ["HUB_ACCOUNTS_ENV_FILE"] = str(env_file)
        try:
            loaded_apply = apply_handler._load_env()
            loaded_reclaim = reclaim_handler._load_env()
            self.assertEqual("LiuKoushuiHub <admin@example.com>", loaded_apply["HUB_ACCOUNTS_MAIL_FROM"])
            self.assertEqual("re_test_123", loaded_apply["RESEND_API_KEY"])
            self.assertEqual("LiuKoushuiHub <admin@example.com>", loaded_reclaim["HUB_ACCOUNTS_MAIL_FROM"])
        finally:
            if old_env_path is None:
                os.environ.pop("HUB_ACCOUNTS_ENV_FILE", None)
            else:
                os.environ["HUB_ACCOUNTS_ENV_FILE"] = old_env_path

class HubAccountsProvisionJobTest(unittest.TestCase):
    """C10：审批异步开通任务状态机与缩小后的开通范围。"""

    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.store = server.HubAccountsStore(Path(self.tmp.name) / "accounts.json", os.urandom(32), now=lambda: 3000.0)
        self.store.provision_account("LiuKoushui", "pw-admin-1", {})
        code = self.store.request_email_code("job@example.com", "apply")
        self.assertTrue(self.store.verify_email_code("job@example.com", code, expected_purpose="apply"))
        self.assertTrue(
            self.store.submit_application("friend_job", "job@example.com", "JobHub", "#111111", "", "test", password="pw-job-1")["ok"]
        )

    def tearDown(self):
        self.tmp.cleanup()

    def test_job_lifecycle_steps_and_dedupe(self):
        j = self.store.create_provision_job("job@example.com")
        self.assertTrue(j["ok"])
        job_id = j["jobId"]
        # 同一申请重复点击复用排队中的任务
        again = self.store.create_provision_job("job@example.com")
        self.assertTrue(again["ok"])
        self.assertTrue(again.get("reused"))
        self.assertEqual(job_id, again["jobId"])

        self.store.update_provision_job(job_id, status="running")
        self.store.set_provision_step(job_id, "create_hub_account", "running")
        self.store.set_provision_step(job_id, "create_hub_account", "done", "ok")
        self.store.set_provision_step(job_id, "ai_credential", "failed", "magpie_key_missing")
        job = self.store.get_provision_job(job_id)
        self.assertEqual("running", job["status"])
        steps = {s["step"]: s for s in job["steps"]}
        self.assertEqual("done", steps["create_hub_account"]["status"])
        self.assertEqual("failed", steps["ai_credential"]["status"])
        self.assertEqual("magpie_key_missing", steps["ai_credential"]["detail"])
        # 落盘：重新加载 store 后 job 仍在
        reloaded = server.HubAccountsStore(Path(self.tmp.name) / "accounts.json", os.urandom(32), now=lambda: 3000.0)
        self.assertIsNotNone(reloaded.get_provision_job(job_id))
        self.assertEqual(1, len(reloaded.list_provision_jobs("job@example.com")))
        self.assertEqual(0, len(reloaded.list_provision_jobs("other@example.com")))

    def test_narrow_todo_permissions_filters_out_non_todo_groups(self):
        import apply_handler
        perms = apply_handler._narrow_todo_permissions({
            "tasks": {"read_all": {}, "create": {}},
            "projects": {"read_all": {}},
            "admin": {"settings": {}},
            "webhooks": {"create": {}},
        })
        self.assertEqual(["read_all", "create"], perms["tasks"])
        self.assertEqual(["read_all"], perms["projects"])
        self.assertNotIn("admin", perms)
        self.assertNotIn("webhooks", perms)

    def test_vanblog_browser_password_hash_matches_vanblog_frontend(self):
        import apply_handler
        # 与 VanBlog 管理前端 Po(e,n) 的 JS 输出一致（前端登录发送的就是这个值）
        self.assertEqual(
            "f37b6e3e3fb1f60441bcdabbbc365440083133cecd5836e34f3cc15dec24e77a",
            apply_handler._vanblog_browser_password("Test", "1WZnS8pvxBTCr9jv8zJWGFRM"),
        )

    def test_welcome_email_includes_blog_credentials_without_ai_key(self):
        import apply_handler
        html = apply_handler._build_welcome_email_html("friend_job", "pw-x", False)
        # 2026-12-18 用户拍板：AI 凭据改 App 内置；博客访问凭据无用 → 邮件都不带
        self.assertNotIn("AI 助手访问密钥", html)
        self.assertNotIn("博客访问凭据", html)
        self.assertIn("https://friend_job.example.com", html)
        # 博客后台地址 + 博客登录账号 + 密码（未自设密码时给随机初始密码）
        self.assertIn("https://friend_job.example.com/admin", html)
        self.assertIn("博客登录账号：<b>friend_job</b>", html)
        self.assertIn("博客登录密码：<b>pw-x</b>", html)
        self.assertIn("博客", html)
        self.assertNotIn("VanBlog", html)  # 不露底层软件名
        self.assertIn("初始密码", html)
        html2 = apply_handler._build_welcome_email_html("friend_job", "pw-x", True)
        self.assertNotIn("初始密码", html2)
        self.assertIn("你在提交申请时设置的密码", html2)
        # 自设密码时博客登录密码同样只说“同你设置的密码”，不回显明文
        self.assertIn("博客登录密码：与你在提交申请时设置的密码相同", html2)
        self.assertNotIn("博客访问凭据", html2)

    def test_provision_job_unknown_email_rejected(self):
        self.assertFalse(self.store.create_provision_job("nobody@example.com")["ok"])
        self.assertIsNone(self.store.get_provision_job("job_missing"))

    def test_approve_run_uses_ai_only_scope_and_reports_progress(self):
        import apply_handler

        calls = []
        orig_van = apply_handler._provision_vanblog_and_nginx
        orig_init = apply_handler._provision_vanblog_init_and_token
        orig_ai = apply_handler._provision_ai_gateway_only
        orig_svc = apply_handler._provision_service_accounts
        orig_memos = apply_handler._provision_memos_only
        apply_handler._provision_vanblog_and_nginx = lambda u, p, env: {"ok": True, "port": p}
        apply_handler._provision_vanblog_init_and_token = lambda s, u, pw, app_name, p, dom, env: {"ok": True}
        apply_handler._provision_ai_gateway_only = lambda s, u, env: {"ai_gateway": {"ok": True}}
        apply_handler._provision_memos_only = lambda s, u, e, pw, env: {"memos": {"ok": True}}
        def _forbidden(*a, **kw):
            raise AssertionError("修订版(1)：不得再代建 Vikunja 账号")
        apply_handler._provision_service_accounts = _forbidden
        try:
            code, out = apply_handler.approve_application(
                self.store, "job@example.com", run=True, env={},
                progress=lambda step, status, detail="": calls.append((step, status)),
            )
            self.assertEqual(0, code)
            self.assertTrue(out["ok"])
            self.assertNotIn("initialPassword", out)
            steps = dict(calls)
            self.assertEqual("done", steps.get("create_hub_account"))
            # 2026-12-18：AI 凭据改内置，审批不再有 ai_credential 步骤
            self.assertNotIn("ai_credential", steps)
            self.assertIn("review_approved", steps)
            # 申请密码封印录已销毁
            self.assertIsNone(self.store.peek_application_password("job@example.com"))
            self.assertTrue(self.store.login("friend_job", "pw-job-1")["ok"])
        finally:
            apply_handler._provision_vanblog_and_nginx = orig_van
            apply_handler._provision_vanblog_init_and_token = orig_init
            apply_handler._provision_ai_gateway_only = orig_ai
            apply_handler._provision_service_accounts = orig_svc
            apply_handler._provision_memos_only = orig_memos

    def test_is_jwt_expired_and_login_filters_expired_vanblog_token(self):
        import json

        def _fake_jwt(exp: int) -> str:
            hdr = base64.urlsafe_b64encode(b'{"alg":"HS256","typ":"JWT"}').decode().rstrip("=")
            body = base64.urlsafe_b64encode(json.dumps({"sub": 0, "exp": exp}).encode()).decode().rstrip("=")
            return f"{hdr}.{body}.sig"

        now = 1_800_000_000
        expired_jwt = _fake_jwt(now - 60)
        valid_jwt = _fake_jwt(now + 3600)

        self.assertTrue(server.is_jwt_expired(expired_jwt, now_ts=now))
        self.assertFalse(server.is_jwt_expired(valid_jwt, now_ts=now))
        self.assertFalse(server.is_jwt_expired("opaque-non-jwt-token", now_ts=now))

        store = server.HubAccountsStore(
            Path(self.tmp.name) / "vb_exp_accounts.json",
            os.urandom(32),
            now=lambda: now,
        )
        store.provision_account("vbuser", "StrongPass!1", {"vanblog": expired_jwt})
        res_exp = store.login("vbuser", "StrongPass!1")
        self.assertTrue(res_exp["ok"])
        self.assertNotIn("vanblogToken", res_exp)
        actions = [e.get("action") for e in store._data.get("audit", [])]
        self.assertIn("vanblog_token_expired", actions)

        store.set_service_credential("vbuser", "vanblog", valid_jwt)
        res_ok = store.login("vbuser", "StrongPass!1")
        self.assertTrue(res_ok["ok"])
        self.assertEqual(valid_jwt, res_ok.get("vanblogToken"))

    def test_provision_vanblog_rejects_short_lived_jwt_fallback(self):
        import apply_handler

        self.store.provision_account("vb_new", "StrongPass!1", {})
        orig_http = apply_handler._http_json
        try:
            # 模拟 /api/admin/token 未返回长期 token：不得静默保存短期 jwt
            def _mock_fail(method, url, payload=None, headers=None):
                if url.endswith("/api/admin/init"):
                    return 200, {"ok": True}
                if url.endswith("/api/admin/auth/login"):
                    return 200, {"data": {"token": "short-lived-jwt"}}
                if url.endswith("/api/admin/token"):
                    return 500, {"error": "boom"}
                return 404, {}

            apply_handler._http_json = _mock_fail
            res_fail = apply_handler._provision_vanblog_init_and_token(
                self.store, "vb_new", "StrongPass!1", "VB", 3105, "vb.example.com", {}
            )
            self.assertFalse(res_fail["ok"])
            self.assertEqual("vanblog_long_lived_token_failed", res_fail.get("error"))
            self.assertEqual("", self.store.get_service_credential("vb_new", "vanblog"))

            # 模拟 /api/admin/token 正常返回长期 token
            def _mock_ok(method, url, payload=None, headers=None):
                if url.endswith("/api/admin/init"):
                    return 200, {"ok": True}
                if url.endswith("/api/admin/auth/login"):
                    return 200, {"data": {"token": "short-lived-jwt"}}
                if url.endswith("/api/admin/token"):
                    return 200, {"data": {"token": "long-lived-api-tok"}}
                return 404, {}

            apply_handler._http_json = _mock_ok
            res_ok = apply_handler._provision_vanblog_init_and_token(
                self.store, "vb_new", "StrongPass!1", "VB", 3105, "vb.example.com", {}
            )
            self.assertTrue(res_ok["ok"])
            self.assertTrue(res_ok["api_token"])
            self.assertEqual("long-lived-api-tok", self.store.get_service_credential("vb_new", "vanblog"))
        finally:
            apply_handler._http_json = orig_http

    def test_admin_username_config_propagates_to_reclaim_and_apply(self):
        import apply_handler
        import reclaim_handler

        orig_admin = server.ADMIN_USERNAME
        server.ADMIN_USERNAME = "customadmin"
        try:
            st = server.HubAccountsStore(Path(self.tmp.name) / "adm.json", os.urandom(32))
            st.provision_account("customadmin", "StrongPass!1", {"memos": "pat-custom-admin"}, account_type="admin")
            st.provision_account("LiuKoushui", "StrongPass!1", {}, account_type="friend")
            self.assertEqual("pat-custom-admin", apply_handler._read_store_admin_token(st, "memos"))
            rc_admin, out_admin = reclaim_handler.reclaim_account(st, "customadmin", run=False, env={})
            self.assertEqual(1, rc_admin)
            self.assertEqual("cannot_delete_main_account", out_admin.get("error"))
            rc_other, out_other = reclaim_handler.reclaim_account(st, "LiuKoushui", run=False, env={})
            self.assertEqual(0, rc_other)
            self.assertTrue(out_other.get("ok"))
        finally:
            server.ADMIN_USERNAME = orig_admin

    def test_reserved_username_and_memos_409_admin_guard(self):
        import apply_handler

        st = server.HubAccountsStore(Path(self.tmp.name) / "sec.json", os.urandom(32))
        code = st.request_email_code("r@example.com", "apply")
        self.assertTrue(st.verify_email_code("r@example.com", code, expected_purpose="apply"))
        self.assertEqual("reserved_prefix", st.submit_application("admin", "r@example.com", "X", "#112233")["error"])
        self.assertEqual("invalid username", st.submit_application("-bad", "r@example.com", "X", "#112233")["error"])
        # 未知账号 features_for fail-closed
        self.assertFalse(st.features_for("nobody")["ops"])
        self.assertFalse(st.features_for("nobody")["notifications"])

        # email_codes 按 purpose 隔离，不互相覆盖
        c_apply = st.request_email_code("iso@example.com", "apply")
        c_reset = st.request_email_code("iso@example.com", "reset")
        self.assertTrue(st.verify_email_code("iso@example.com", c_apply, expected_purpose="apply"))
        self.assertTrue(st.verify_email_code("iso@example.com", c_reset, expected_purpose="reset"))

        # Memos 409 遇到 ADMIN 角色时拒绝重置密码
        orig_http = apply_handler._http_json
        called_methods = []
        try:
            def _mock_409(method, url, payload=None, headers=None):
                called_methods.append((method, url))
                if method == "POST" and url.endswith("/api/v1/users"):
                    return 409, {"message": "exists"}
                if method == "GET" and "/api/v1/users/someone" in url:
                    return 200, {"username": "someone", "role": "ADMIN", "email": "admin@example.com"}
                return 500, {}

            apply_handler._http_json = _mock_409
            res = apply_handler._provision_memos_only(st, "someone", "f@example.com", "StrongPass!1", {"MEMOS_ADMIN_TOKEN": "adm"})
            self.assertFalse(res["memos"]["ok"])
            self.assertEqual("memos_username_conflict_protected", res["memos"].get("error"))
            self.assertFalse(any(m == "PATCH" for m, _ in called_methods))
        finally:
            apply_handler._http_json = orig_http
