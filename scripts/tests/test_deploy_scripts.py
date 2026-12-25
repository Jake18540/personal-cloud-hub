#!/usr/bin/env python3
"""Unit tests for deployment automation scripts (Halo pages, version.json, notice manager)."""

import json
import os
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path
from unittest import mock

SCRIPTS_DIR = Path(__file__).resolve().parents[1]
if str(SCRIPTS_DIR) not in sys.path:
    sys.path.insert(0, str(SCRIPTS_DIR))

import create_app_page  # noqa: E402
import deploy_notice  # noqa: E402
import generate_version_json  # noqa: E402
import halo_deploy_utils  # noqa: E402


class HaloDeployUtilsTest(unittest.TestCase):
    def _sample_inputs(self):
        singlepage_data = {
            "spec": {"title": "站点导航", "publishTime": "2026-11-14T10:00:00Z"},
            "metadata": {"name": "hub-portal-nav", "version": 1, "creationTimestamp": "2026-11-14T10:00:00Z"},
        }
        snapshot_data = {
            "spec": {"rawPatch": "<h1>Hi</h1>"},
            "metadata": {"name": "hub-portal-nav-snapshot", "creationTimestamp": "2026-11-14T10:00:00Z"},
        }
        counter_data = {
            "visit": 1,
            "upvote": 0,
            "metadata": {"name": "singlepages.content.halo.run/hub-portal-nav", "version": 1},
        }
        menu_item_data = {
            "spec": {"displayName": "导航"},
            "metadata": {"name": "menu-item-hub-portal", "version": 1, "creationTimestamp": "2026-11-14T10:00:00Z"},
        }
        primary_menu_data = {"spec": {"menuItems": ["menu-item-home", "menu-item-hub-download"]}}
        return singlepage_data, snapshot_data, counter_data, menu_item_data, primary_menu_data

    def test_build_sql_uses_transaction_and_non_destructive_counter(self):
        sp, sn, cnt, mi, menu = self._sample_inputs()
        sql = halo_deploy_utils.build_halo_page_deploy_sql(
            page_id="hub-portal-nav",
            snapshot_id="hub-portal-nav-snapshot",
            menu_item_id="menu-item-hub-portal",
            singlepage_data=sp,
            snapshot_data=sn,
            counter_data=cnt,
            menu_item_data=mi,
            primary_menu_data=menu,
            menu_insert_before="menu-item-hub-download",
        )
        lines = sql.splitlines()
        self.assertEqual(lines[0], "START TRANSACTION;")
        self.assertEqual(lines[-1], "COMMIT;")
        self.assertNotIn("REPLACE INTO", sql)
        self.assertIn("ON DUPLICATE KEY UPDATE DATA = VALUES(DATA), version = version + 1", sql)
        self.assertIn("WHERE NOT EXISTS (SELECT 1 FROM extensions WHERE name = '/registry/metrics.halo.run/counters/singlepages.content.halo.run/hub-portal-nav')", sql)
        # Verify portal menu item inserted before download menu item
        self.assertIn('"menu-item-hub-portal", "menu-item-hub-download"', sql)

    def test_merge_existing_metadata_preserves_creation_timestamp_and_bumps_version(self):
        sp, sn, cnt, mi, menu = self._sample_inputs()
        existing_sp = {
            "spec": {"publishTime": "2026-11-10T13:09:17.728711Z"},
            "metadata": {"version": 4, "creationTimestamp": "2026-11-10T13:09:17.728711Z"},
        }
        sql = halo_deploy_utils.build_halo_page_deploy_sql(
            page_id="hub-portal-nav",
            snapshot_id="hub-portal-nav-snapshot",
            menu_item_id="menu-item-hub-portal",
            singlepage_data=sp,
            snapshot_data=sn,
            counter_data=cnt,
            menu_item_data=mi,
            primary_menu_data=menu,
            existing_singlepage=existing_sp,
        )
        self.assertIn("2026-11-10T13:09:17.728711Z", sql)
        self.assertIn('"version": 5', sql)

    def test_execute_sql_transactional_cleans_temp_file_on_failure(self):
        created_paths = []
        original_named_temp = tempfile.NamedTemporaryFile

        def tracking_temp(*args, **kwargs):
            tf = original_named_temp(*args, **kwargs)
            created_paths.append(tf.name)
            return tf

        with mock.patch("halo_deploy_utils.tempfile.NamedTemporaryFile", side_effect=tracking_temp):
            with mock.patch("halo_deploy_utils.run_mysql_query", side_effect=RuntimeError("boom")):
                with self.assertRaises(RuntimeError):
                    halo_deploy_utils.execute_sql_transactional("SELECT 1;")

        self.assertEqual(len(created_paths), 1)
        self.assertFalse(os.path.exists(created_paths[0]))


class GenerateVersionJsonTest(unittest.TestCase):
    def test_handles_backslashes_and_triple_quotes_in_changelog(self):
        tricky_changelog = '1. 修复 """引号""" 与 \\n 反斜杠\n2. 路径 C:\\temp\\app 正常显示'
        with tempfile.TemporaryDirectory() as tmpdir:
            out_path = os.path.join(tmpdir, "version.json")
            env = os.environ.copy()
            env.update(
                {
                    "NEW_CODE": "82",
                    "NEW_VERSION": "1.4.48",
                    "CHANGELOG": tricky_changelog,
                    "TARGET_APK": "LiuKoushui-1.4.48.apk",
                    "FILE_SIZE": "12345678",
                    "APK_SHA256": "deadbeef" * 8,
                    "CURRENT_TIME": "2026-11-14 17:45",
                }
            )
            subprocess.run(
                [
                    sys.executable,
                    str(SCRIPTS_DIR / "generate_version_json.py"),
                    "--output",
                    out_path,
                    "--skip-fetch",
                ],
                env=env,
                check=True,
            )
            with open(out_path, "r", encoding="utf-8") as f:
                data = json.load(f)
            self.assertEqual(data["versionCode"], 82)
            self.assertEqual(data["changelog"], tricky_changelog)
            self.assertEqual(data["history"][0]["changelog"], tricky_changelog)

    def test_fetch_existing_version_json_fails_closed_on_network_error_without_cache(self):
        with tempfile.TemporaryDirectory() as tmpdir:
            missing_cache = os.path.join(tmpdir, "missing_cache.json")
            with mock.patch("urllib.request.urlopen", side_effect=OSError("timed out")):
                with self.assertRaises(RuntimeError):
                    generate_version_json.fetch_existing_version_json(
                        "https://example.invalid/version.json",
                        retries=2,
                        fallback_cache_path=missing_cache,
                    )

    def test_fetch_existing_version_json_allows_404_and_uses_cache_on_outage(self):
        err_404 = generate_version_json.urllib.error.HTTPError(
            "https://example.invalid/version.json", 404, "Not Found", {}, None
        )
        with tempfile.TemporaryDirectory() as tmpdir:
            missing_cache = os.path.join(tmpdir, "missing_cache.json")
            with mock.patch("urllib.request.urlopen", side_effect=err_404):
                res_404 = generate_version_json.fetch_existing_version_json(
                    "https://example.invalid/version.json",
                    retries=1,
                    fallback_cache_path=missing_cache,
                )
            self.assertEqual(res_404, {})

            cache_path = os.path.join(tmpdir, "cache.json")
            with open(cache_path, "w", encoding="utf-8") as cf:
                json.dump({"history": [{"versionCode": 88}, {"versionCode": 87}]}, cf)
            with mock.patch("urllib.request.urlopen", side_effect=OSError("502")):
                res_cached = generate_version_json.fetch_existing_version_json(
                    "https://example.invalid/version.json",
                    retries=1,
                    fallback_cache_path=cache_path,
                )
            self.assertEqual(len(res_cached["history"]), 2)

    def test_build_version_payload_binds_source_commit_and_tag(self):
        payload = generate_version_json.build_version_payload(
            new_code=200,
            new_version="9.9.9",
            changelog="test",
            download_url="https://example.invalid/app.apk",
            file_size=123,
            sha256_hash="ab" * 32,
            publish_time="2026-12-18 17:00",
            existing_data={},
            source_commit="deadbeefcafebabe",
            source_tag="v9.9.9",
        )
        self.assertEqual("deadbeefcafebabe", payload["sourceCommit"])
        self.assertEqual("v9.9.9", payload["sourceTag"])


class DeployNoticeTest(unittest.TestCase):
    def test_compute_notice_id_is_deterministic_by_content(self):
        id1 = deploy_notice.compute_notice_id(
            title="版本更新",
            content="修复问题",
            notice_type="DIALOG",
            frequency="ONCE_PER_VERSION",
            action_url="hub://tab/settings",
            min_version=None,
            max_version=None,
        )
        id2 = deploy_notice.compute_notice_id(
            title="版本更新",
            content="修复问题",
            notice_type="DIALOG",
            frequency="ONCE_PER_VERSION",
            action_url="hub://tab/settings",
            min_version=None,
            max_version=None,
        )
        id3 = deploy_notice.compute_notice_id(
            title="版本更新 v2",
            content="修复问题",
            notice_type="DIALOG",
            frequency="ONCE_PER_VERSION",
            action_url="hub://tab/settings",
            min_version=None,
            max_version=None,
        )
        self.assertEqual(id1, id2)
        self.assertNotEqual(id1, id3)

    def test_merge_notices_preserves_unrelated_notices_and_replaces_prefix(self):
        existing = [
            {"id": "notice_old_release", "title": "LiuKoushuiHub v1.4.47 版本发布"},
            {"id": "notice_pinned_blog", "title": "站点维护通知"},
        ]
        new_notice = {"id": "notice_new_release", "title": "LiuKoushuiHub v1.4.48 版本发布"}
        merged = deploy_notice.merge_notices(
            existing,
            new_notice,
            replace=False,
            replace_title_prefix="LiuKoushuiHub v",
        )
        self.assertEqual([m["id"] for m in merged], ["notice_new_release", "notice_pinned_blog"])

    def test_clear_refuses_non_interactive_without_yes_when_notices_exist(self):
        with mock.patch("deploy_notice.fetch_online_notice", return_value={"version": 1, "notices": [{"id": "n1", "title": "公告"}]}):
            with mock.patch("sys.stdin.isatty", return_value=False):
                with mock.patch("sys.argv", ["deploy_notice.py", "--clear"]):
                    with self.assertRaises(SystemExit) as ctx:
                        deploy_notice.main()
                    self.assertNotEqual(ctx.exception.code, 0)


class PageBuildersFailClosedAndProbeTest(unittest.TestCase):
    def test_load_version_manifest_fails_closed_when_sources_unavailable(self):
        with mock.patch.dict(os.environ, {}, clear=False):
            with mock.patch("halo_deploy_utils.os.path.exists", return_value=False):
                with mock.patch("halo_deploy_utils.urllib.request.urlopen", side_effect=OSError("network down")):
                    with self.assertRaises(RuntimeError):
                        halo_deploy_utils.load_version_manifest(version_json_path="/nonexistent/version.json")

    def test_load_version_manifest_rejects_version_mismatch(self):
        with tempfile.TemporaryDirectory() as tmpdir:
            vp = os.path.join(tmpdir, "version.json")
            with open(vp, "w", encoding="utf-8") as f:
                json.dump({"versionName": "1.4.48", "versionCode": 82, "fileSize": 15000000}, f)
            with self.assertRaises(RuntimeError):
                halo_deploy_utils.load_version_manifest(version_json_path=vp, expected_version="1.4.50")

    def test_create_portal_page_renders_degraded_status_from_probe(self):
        import create_portal_page  # noqa: E402

        with tempfile.TemporaryDirectory() as tmpdir:
            vp = os.path.join(tmpdir, "version.json")
            with open(vp, "w", encoding="utf-8") as f:
                json.dump({"versionName": "1.4.50", "versionCode": 84, "fileSize": 15800000}, f)

            def fake_probe(url, allow_protected_tls_error=False):
                if "memos." in url:
                    return ("degraded", "服务异常")
                if allow_protected_tls_error:
                    return ("protected", "受控访问")
                return ("online", "正常运行")

            with mock.patch.dict(os.environ, {"HUB_VERSION_JSON_PATH": vp, "HUB_EXPECTED_VERSION": "1.4.50"}):
                html = create_portal_page.build_portal_page_html(probe_fn=fake_probe)

            self.assertIn("v1.4.50", html)
            self.assertIn("portal-pulse-red", html)
            self.assertIn("服务异常", html)
            self.assertNotIn("v1.4.17", html)
            self.assertNotIn("https://example.com/todo", html)
            self.assertNotIn("https://todo.example.com", html)
            self.assertNotIn("Vikunja 待办管理", html)


class FeedbackSnapshotScriptTest(unittest.TestCase):
    def test_concurrent_feedback_snapshot_flock_prevents_corruption(self):
        import http.server
        import threading
        import time

        payload = json.dumps(
            {
                "code": 0,
                "items": [
                    {"id": "memos/1", "updated_at": "2026-11-19T10:00:00Z"},
                    {"id": "memos/2", "updated_at": "2026-11-19T11:00:00Z"},
                ],
                "next_cursor": None,
            }
        ).encode("utf-8")

        class SlowHandler(http.server.BaseHTTPRequestHandler):
            def do_GET(self):
                time.sleep(0.5)
                self.send_response(200)
                self.send_header("Content-Type", "application/json")
                self.end_headers()
                self.wfile.write(payload)

            def log_message(self, format, *args):
                pass

        server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), SlowHandler)
        thread = threading.Thread(target=server.serve_forever, daemon=True)
        thread.start()
        try:
            with tempfile.TemporaryDirectory() as tmpdir:
                out_path = os.path.join(tmpdir, "feedback.json")
                env = os.environ.copy()
                env["FEEDBACK_SNAPSHOT_OUT"] = out_path
                env["FEEDBACK_SNAPSHOT_URL"] = f"http://127.0.0.1:{server.server_port}/api/public/feedback"

                script_path = str(SCRIPTS_DIR / "feedback_snapshot.sh")
                p1 = subprocess.Popen(["bash", script_path], env=env, stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True)
                time.sleep(0.1)
                p2 = subprocess.Popen(["bash", script_path], env=env, stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True)

                out1, _ = p1.communicate(timeout=10)
                out2, _ = p2.communicate(timeout=10)

                self.assertEqual(p1.returncode, 0)
                self.assertEqual(p2.returncode, 0)
                self.assertTrue("[SKIP]" in out2 or "[SKIP]" in out1)

                with open(out_path, "r", encoding="utf-8") as f:
                    result = json.load(f)
                self.assertEqual(result["count"], 2)
                self.assertEqual(len(result["items"]), 2)
                # Ensure no stray temp files remain
                leftover = [name for name in os.listdir(tmpdir) if ".tmp." in name]
                self.assertEqual(leftover, [])
        finally:
            server.shutdown()
            server.server_close()

    def test_corrupted_baseline_snapshot_exits_nonzero_without_overwriting(self):
        with tempfile.TemporaryDirectory() as tmpdir:
            out_path = os.path.join(tmpdir, "feedback.json")
            with open(out_path, "w", encoding="utf-8") as f:
                f.write("{broken-json")
            env = os.environ.copy()
            env["FEEDBACK_SNAPSHOT_OUT"] = out_path
            proc = subprocess.run(
                ["bash", str(SCRIPTS_DIR / "feedback_snapshot.sh")],
                env=env,
                capture_output=True,
                text=True,
                timeout=10,
            )
            self.assertNotEqual(proc.returncode, 0)
            with open(out_path, "r", encoding="utf-8") as f:
                self.assertEqual(f.read(), "{broken-json")


class Review20261126InfraAndHtmlTest(unittest.TestCase):
    def test_build_app_page_html_escapes_angle_brackets_and_ampersands(self):
        manifest = {
            "versionCode": 90,
            "versionName": "1.4.56",
            "fileSize": 15900000,
            "history": [
                {
                    "versionCode": 90,
                    "versionName": "1.4.56",
                    "publishTime": "2026-11-26 15:30",
                    "changelog": "1. 修复 A & B 的崩溃\n2. 新增：条件 x<y 的高亮",
                }
            ],
        }
        with tempfile.TemporaryDirectory() as tmpdir:
            vp = os.path.join(tmpdir, "version.json")
            with open(vp, "w", encoding="utf-8") as f:
                json.dump(manifest, f, ensure_ascii=False)
            with mock.patch.dict(os.environ, {"HUB_VERSION_JSON_PATH": vp, "HUB_EXPECTED_VERSION": "1.4.56"}):
                rendered = create_app_page.build_app_page_html()

        self.assertIn("修复 A &amp; B 的崩溃", rendered)
        self.assertIn("<strong>新增</strong>：条件 x&lt;y 的高亮", rendered)
        self.assertNotIn("<li>新增：条件 x<y", rendered)
        self.assertNotIn("修复 A & B 的崩溃</li>", rendered)

    def test_restart_halo_and_wait_ready_polls_until_200_and_fails_closed_on_timeout(self):
        attempts = []
        restarts = []

        def fake_restart():
            restarts.append(1)

        def recovering_probe(url):
            attempts.append(url)
            # First round returns 502; second round returns 200
            return 502 if len(attempts) <= 2 else 200

        halo_deploy_utils.restart_halo_and_wait_ready(
            ["https://example.com/download", "https://example.com/portal"],
            timeout_seconds=10.0,
            poll_interval=0.01,
            restart_fn=fake_restart,
            probe_fn=recovering_probe,
            sleep_fn=lambda _: None,
        )
        self.assertEqual(len(restarts), 1)
        self.assertEqual(len(attempts), 4)

        with self.assertRaises(RuntimeError):
            halo_deploy_utils.restart_halo_and_wait_ready(
                ["https://example.com/download"],
                timeout_seconds=0.0,
                poll_interval=0.0,
                restart_fn=lambda: None,
                probe_fn=lambda _: 502,
                sleep_fn=lambda _: None,
            )

    def test_build_sql_fails_closed_when_primary_menu_missing(self):
        sp, sn, cnt, mi, _ = HaloDeployUtilsTest()._sample_inputs()
        with self.assertRaises(ValueError):
            halo_deploy_utils.build_halo_page_deploy_sql(
                page_id="hub-app-download",
                snapshot_id="hub-app-download-snapshot",
                menu_item_id="menu-item-hub-download",
                singlepage_data=sp,
                snapshot_data=sn,
                counter_data=cnt,
                menu_item_data=mi,
                primary_menu_data=None,
            )

    def test_nginx_repo_self_contained_upgrade_map_and_single_app_cache_control(self):
        repo_root = SCRIPTS_DIR.parent
        nginx_dir = repo_root / "nginx"
        global_conf = (nginx_dir / "00-global-limits.conf").read_text(encoding="utf-8")
        self.assertIn("map $http_upgrade $hub_connection_upgrade", global_conf)

        for conf_file in nginx_dir.glob("*.conf"):
            active_lines = "\n".join(
                line for line in conf_file.read_text(encoding="utf-8").splitlines()
                if not line.lstrip().startswith("#")
            )
            self.assertNotIn(
                "$connection_upgrade",
                active_lines,
                f"{conf_file.name} 指令中不应引用外部未定义变量 $connection_upgrade",
            )

        for site_name in ("example.com.conf", "notice.example.com.conf"):
            content = (nginx_dir / site_name).read_text(encoding="utf-8")
            app_block = content.split("location ^~ /app/", 1)[1].split("}", 1)[0]
            self.assertIn("add_header Cache-Control", app_block)
            self.assertNotIn("expires -1;", app_block)

        publish_path = repo_root / "publish_app.sh"
        if publish_path.is_file():
            publish_sh = publish_path.read_text(encoding="utf-8")
            self.assertIn("deploy_vanblog_pages.py", publish_sh)
            self.assertIn("deploy_notice.py", publish_sh)

    def test_portal_copy_link_validates_clipboard_and_execcommand_result(self):
        manifest = {
            "versionCode": 94,
            "versionName": "1.4.60",
            "fileSize": 15958207,
            "history": [],
        }
        with tempfile.TemporaryDirectory() as tmpdir:
            vp = os.path.join(tmpdir, "version.json")
            with open(vp, "w", encoding="utf-8") as f:
                json.dump(manifest, f, ensure_ascii=False)
            with mock.patch.dict(os.environ, {"HUB_VERSION_JSON_PATH": vp, "HUB_EXPECTED_VERSION": "1.4.60"}):
                import create_portal_page
                rendered = create_portal_page.build_portal_page_html()

        self.assertIn(".catch(() => fallbackExecCopy(url, btnElement))", rendered)
        self.assertIn("ok = !!document.execCommand('copy');", rendered)
        self.assertIn("markCopyFailed(url, btnElement);", rendered)
        fn_body = rendered.split("function copyPortalLink", 1)[1].split("function showToast", 1)[0]
        self.assertNotIn("textSpan.innerText = '已复制!'", fn_body)

    def test_app_page_package_name_and_literal_newline_changelog(self):
        manifest = {
            "versionCode": 95,
            "versionName": "1.4.61",
            "fileSize": 15958219,
            "history": [
                {
                    "versionCode": 95,
                    "versionName": "1.4.61",
                    "changelog": "1. 修复紧急待办通知渠道\\n2. 修复门户复制校验",
                    "publishTime": "2026-12-02 15:03",
                }
            ],
        }
        with tempfile.TemporaryDirectory() as tmpdir:
            vp = os.path.join(tmpdir, "version.json")
            with open(vp, "w", encoding="utf-8") as f:
                json.dump(manifest, f, ensure_ascii=False)
            with mock.patch.dict(os.environ, {"HUB_VERSION_JSON_PATH": vp, "HUB_EXPECTED_VERSION": "1.4.61"}):
                rendered = create_app_page.build_app_page_html()

        self.assertIn("online.liukoushuiblog.hub", rendered)
        self.assertNotIn("com.liukoushui.hub", rendered)
        self.assertIn("<li>修复紧急待办通知渠道</li>", rendered)
        self.assertIn("<li>修复门户复制校验</li>", rendered)

    def test_nginx_blocks_notice_secrets_and_preserves_hsts(self):
        repo_root = SCRIPTS_DIR.parent
        nginx_dir = repo_root / "nginx"
        notice_conf = (nginx_dir / "notice.example.com.conf").read_text(encoding="utf-8")
        main_conf = (nginx_dir / "example.com.conf").read_text(encoding="utf-8")

        self.assertIn("secret\\.key", notice_conf)
        self.assertIn("secret\\.key", main_conf)
        self.assertIn("location ^~ /memos/", main_conf)
        self.assertIn("location ^~ /api/v1/", main_conf)
        for block in (
            notice_conf.split("location ^~ /app/", 1)[1].split("}", 1)[0],
            main_conf.split("location ^~ /app/", 1)[1].split("}", 1)[0],
            main_conf.split("location ^~ /notice-admin/", 1)[1],
        ):
            self.assertIn("Strict-Transport-Security", block)

    def test_load_version_manifest_prefer_url_skips_local_and_probe_tls_405(self):
        with tempfile.TemporaryDirectory() as tmpdir:
            stale_path = os.path.join(tmpdir, "version.json")
            with open(stale_path, "w", encoding="utf-8") as f:
                json.dump({"versionCode": 90, "versionName": "1.4.56", "fileSize": 100}, f)

            online_payload = json.dumps({"versionCode": 95, "versionName": "1.4.61", "fileSize": 15958219}).encode("utf-8")

            class FakeResp:
                def __init__(self, body=b"", status=200):
                    self._body = body
                    self.status = status
                def read(self):
                    return self._body
                def __enter__(self):
                    return self
                def __exit__(self, *args):
                    return False

            with mock.patch("urllib.request.urlopen", return_value=FakeResp(online_payload)) as mock_open:
                res = halo_deploy_utils.load_version_manifest(
                    version_json_path=stale_path,
                    expected_version="1.4.61",
                    prefer_url=True,
                )
            self.assertEqual(res["versionName"], "1.4.61")
            self.assertTrue(mock_open.called)

            import ssl as _ssl
            import urllib.error as _uerr
            calls = []
            def fake_urlopen(req, timeout=3.0, context=None):
                calls.append((req.get_method(), context is not None))
                if context is None:
                    raise _uerr.URLError(_ssl.SSLCertVerificationError("self signed"))
                if req.get_method() == "HEAD":
                    raise _uerr.HTTPError(req.full_url, 405, "Method Not Allowed", {}, None)
                return FakeResp(status=200)

            with mock.patch("urllib.request.urlopen", side_effect=fake_urlopen):
                st, _ = halo_deploy_utils.probe_service_status("https://127.0.0.1:8443", allow_protected_tls_error=True)
            self.assertEqual(st, "degraded")
            self.assertIn(("HEAD", False), calls)


if __name__ == "__main__":
    unittest.main()
