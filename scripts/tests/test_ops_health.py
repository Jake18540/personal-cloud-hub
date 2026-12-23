#!/usr/bin/env python3
"""Unit tests for generate_ops_health.py (Phase 4 ops_health.json extension)."""

from datetime import datetime
import gzip
import io
import json
import os
from pathlib import Path
import sqlite3
import subprocess
from types import SimpleNamespace
import sys
import tarfile
import tempfile
import unittest

SCRIPTS_DIR = Path(__file__).resolve().parents[1]
REPO_ROOT = SCRIPTS_DIR.parent
KUMA_SCRIPTS_DIR = REPO_ROOT / ".agents" / "skills" / "server-maintenance" / "scripts"
if str(SCRIPTS_DIR) not in sys.path:
    sys.path.insert(0, str(SCRIPTS_DIR))
if str(KUMA_SCRIPTS_DIR) not in sys.path:
    sys.path.insert(0, str(KUMA_SCRIPTS_DIR))

import generate_ops_health  # noqa: E402
try:
    import kuma_daily_report  # noqa: E402
except ImportError:  # Excluded in public OSS snapshot
    kuma_daily_report = None
import sync_offsite_backup  # noqa: E402
import verify_backups  # noqa: E402


class GenerateOpsHealthTest(unittest.TestCase):
    def test_collect_daily_backups_counts_all_eight_core_dbs_and_marks_missing(self) -> None:
        target_day = datetime(2026, 12, 12, 10, 0, 0)
        with tempfile.TemporaryDirectory() as tmpdir:
            # Create 7 of 8 backups + extra vaultwarden_keys archive + stale previous-day file
            for fname, size in [
                ("halo_backup_20261212_033001.sql.gz", 246125),
                ("vanblog_backup_20261212_033001.db.gz", 54210),
                ("vikunja_backup_20261212_033001.sql.gz", 11754),
                ("memos_backup_20261212_033001.db.gz", 18675),
                ("aigateway_backup_20261212_033001.db.gz", 3523823),
                ("kuma_backup_20261212_033001.db.gz", 912828),
                ("vaultwarden_keys_20261212_033001.tar.gz", 1424),
                ("vaultwarden_backup_20261212_033001.db.gz", 105778),
                ("magpie_backup_20261211_033001.tar.gz", 123456),  # yesterday -> should NOT count
            ]:
                (Path(tmpdir) / fname).write_bytes(b"x" * size)

            # Empty file and 20B empty gzip file should NOT count as valid present backup
            (Path(tmpdir) / "halo_backup_20261212_040000.sql.gz").write_bytes(b"")
            with gzip.open(Path(tmpdir) / "magpie_backup_20261212_040000.tar.gz", "wb") as empty_gz:
                empty_gz.write(b"")

            summary = generate_ops_health.collect_daily_backups(backup_dir=tmpdir, target_date=target_day)
            self.assertEqual(summary["date"], "2026-12-12")
            self.assertEqual(summary["ready_count"], 7)
            self.assertEqual(summary["total_count"], 8)

            by_name = {item["name"]: item for item in summary["items"]}
            self.assertTrue(by_name["halo"]["present"])
            self.assertEqual(by_name["halo"]["size_bytes"], 246125)
            # vaultwarden should pick _backup_ DB archive over smaller _keys_ archive
            self.assertTrue(by_name["vaultwarden"]["present"])
            self.assertEqual(by_name["vaultwarden"]["file_name"], "vaultwarden_backup_20261212_033001.db.gz")
            self.assertEqual(by_name["vaultwarden"]["size_bytes"], 105778)
            # magpie only had yesterday's archive
            self.assertFalse(by_name["magpie"]["present"])
            self.assertIsNone(by_name["magpie"]["file_name"])
            self.assertEqual(by_name["magpie"]["size_bytes"], 0)

    def test_collect_disk_metrics_includes_root_and_data_mounts(self) -> None:
        gb = 1024 ** 3
        fake_stats = {
            "/": SimpleNamespace(
                f_blocks=30 * gb // 4096,
                f_frsize=4096,
                f_bsize=4096,
                f_bfree=22 * gb // 4096,
                f_bavail=21 * gb // 4096,
                f_files=100000,
            ),
            "/data": SimpleNamespace(
                f_blocks=30 * gb // 4096,
                f_frsize=4096,
                f_bsize=4096,
                f_bfree=20 * gb // 4096,
                f_bavail=19 * gb // 4096,
                f_files=200000,
            ),
        }
        disks = generate_ops_health.collect_disk_metrics(
            mounts=(("/", "系统盘 /"), ("/data", "数据盘 /data")),
            statvfs_fn=lambda p: fake_stats[p],
            exists_fn=lambda p: p in fake_stats,
        )
        self.assertEqual(len(disks), 2)
        self.assertEqual(disks[0]["mount"], "/")
        self.assertEqual(disks[0]["used_gb"], 8.0)
        self.assertEqual(disks[0]["free_gb"], 21.0)
        self.assertEqual(disks[1]["mount"], "/data")
        self.assertEqual(disks[1]["used_gb"], 10.0)
        self.assertEqual(disks[1]["free_gb"], 19.0)

    def test_build_and_write_ops_health_atomic_preserves_legacy_schema(self) -> None:
        with tempfile.TemporaryDirectory() as tmpdir:
            out_path = os.path.join(tmpdir, "ops_health.json")
            payload = generate_ops_health.build_ops_health_payload(
                backup_dir=tmpdir,
                now_epoch=1797074400,
                target_date=datetime(2026, 12, 12, 12, 0, 0),
            )
            generate_ops_health.write_ops_health_atomic(out_path, payload)
            loaded = json.loads(Path(out_path).read_text(encoding="utf-8"))
            self.assertEqual(loaded["code"], 200)
            self.assertEqual(loaded["timestamp"], 1797074400)
            self.assertEqual(loaded["telemetry_timestamp"], 1797074400)
            self.assertIn("load_average", loaded["vps"])
            self.assertIn("disk", loaded["vps"])
            self.assertIn("disks", loaded["vps"])
            self.assertEqual(loaded["backups"]["total_count"], 8)

    def test_disk_trend_prediction_and_malformed_status_degradation(self) -> None:
        with tempfile.TemporaryDirectory() as tmpdir:
            history_path = os.path.join(tmpdir, "disk_history.json")
            # Seed 10 days of history growing 0.5 GB/day from 10.0 GB -> 15.0 GB on a 30 GB disk
            seed = [
                {"date": "2026-12-03", "mount": "/data", "used_gb": 10.0, "total_gb": 30.0},
                {"date": "2026-12-06", "mount": "/data", "used_gb": 11.5, "total_gb": 30.0},
                {"date": "2026-12-12", "mount": "/data", "used_gb": 14.5, "total_gb": 30.0},
            ]
            Path(history_path).write_text(json.dumps(seed), encoding="utf-8")

            trend = generate_ops_health.update_and_compute_disk_trend(
                disks=[{"mount": "/data", "label": "数据盘 /data", "used_gb": 15.0, "total_gb": 30.0, "usage_pct": 50.0}],
                history_path=history_path,
                target_date=datetime(2026, 12, 13, 12, 0, 0),
            )
            self.assertIsNotNone(trend)
            self.assertEqual(trend["mount"], "/data")
            self.assertEqual(trend["sample_days"], 4)
            self.assertAlmostEqual(trend["avg_daily_delta_gb_30d"], 0.5, places=2)
            # 85% of 30.0 = 25.5 GB -> remaining 10.5 GB at 0.5 GB/day => 21 days
            self.assertEqual(trend["estimated_days_to_85pct"], 21)

            bad_json_path = os.path.join(tmpdir, "corrupt.json")
            Path(bad_json_path).write_text("{corrupt json", encoding="utf-8")
            self.assertIsNone(generate_ops_health.load_optional_json_status(bad_json_path))

            payload = generate_ops_health.build_ops_health_payload(
                backup_dir=tmpdir,
                history_path=history_path,
                offsite_status_path=bad_json_path,
                verify_status_path=bad_json_path,
                target_date=datetime(2026, 12, 13, 12, 0, 0),
            )
            self.assertEqual(payload["offsite_backup"]["status"], "unconfigured")
            self.assertIsNone(payload["backup_verify"])

    def test_verify_backups_validates_sqlite_sql_tar_and_catches_corruption(self) -> None:
        with tempfile.TemporaryDirectory() as tmpdir:
            # Valid SQLite .db.gz
            raw_db = os.path.join(tmpdir, "raw.db")
            conn = sqlite3.connect(raw_db)
            conn.execute("CREATE TABLE t(id INTEGER PRIMARY KEY, val TEXT);")
            conn.execute("INSERT INTO t(val) VALUES ('ok');")
            conn.commit()
            conn.close()
            with open(raw_db, "rb") as src, gzip.open(os.path.join(tmpdir, "memos_backup_20261213_033001.db.gz"), "wb") as dst:
                dst.write(src.read())

            # Valid SQL .sql.gz with Dump completed
            with gzip.open(os.path.join(tmpdir, "halo_backup_20261213_033001.sql.gz"), "wb") as gz:
                gz.write(b"-- MariaDB dump\nCREATE TABLE a (id INT);\n-- Dump completed on 2026-12-13\n")

            # Valid tar.gz
            with tarfile.open(os.path.join(tmpdir, "magpie_backup_20261213_033001.tar.gz"), "w:gz") as tf:
                data = b"config: true\n"
                info = tarfile.TarInfo("config/app.yaml")
                info.size = len(data)
                tf.addfile(info, io.BytesIO(data))

            # Truncated SQL missing Dump completed footer -> fail
            with gzip.open(os.path.join(tmpdir, "vikunja_backup_20261213_033001.sql.gz"), "wb") as gz:
                gz.write(b"-- truncated without completion marker\n")

            res = verify_backups.run_backup_verification(
                backup_dir=tmpdir,
                expected_backups=(
                    ("halo", "Halo"),
                    ("memos", "Memos"),
                    ("magpie", "Magpie"),
                    ("vikunja", "Vikunja"),
                ),
            )
            self.assertFalse(res["passed"])
            self.assertEqual(res["passed_count"], 3)
            self.assertEqual(res["total_count"], 4)
            self.assertEqual(res["failed_names"], ["vikunja"])

    def test_sync_offsite_backup_opt_in_policy_and_redacts_tokens(self) -> None:
        # 1. Legacy dormant non-crypt remote without explicit opt-in -> unconfigured (no false alarm)
        def fake_run_dormant(cmd, **kwargs):
            if "listremotes" in cmd:
                return SimpleNamespace(returncode=0, stdout="gdrive: drive\n", stderr="")
            raise AssertionError("dormant remote should not execute rclone copy without opt-in")

        dormant_res = sync_offsite_backup.sync_offsite_backups(
            backup_dir="/tmp",
            rclone_bin="/usr/bin/rclone",
            run_fn=fake_run_dormant,
        )
        self.assertFalse(dormant_res["configured"])
        self.assertEqual(dormant_res["status"], "unconfigured")

        # 2. Explicitly opted-in remote with expired OAuth -> auth_expired & redacted summary
        def fake_run_expired(cmd, **kwargs):
            return SimpleNamespace(
                returncode=1,
                stdout="",
                stderr="oauth2: couldn't fetch token sk-secret-abc1234567890abcdef1234: invalid_grant",
            )

        res = sync_offsite_backup.sync_offsite_backups(
            backup_dir="/tmp",
            configured_remote="gdrive",
            rclone_bin="/usr/bin/rclone",
            run_fn=fake_run_expired,
        )
        self.assertTrue(res["configured"])
        self.assertEqual(res["status"], "auth_expired")
        self.assertNotIn("sk-secret", res.get("error_summary") or "")

        # 3. Dedicated crypt remote auto-discovered & synced -> ok + 30d prune
        calls = []

        def fake_run_ok(cmd, **kwargs):
            calls.append(cmd)
            if "listremotes" in cmd:
                return SimpleNamespace(returncode=0, stdout="r2crypt: crypt\ngdrive: drive\n", stderr="")
            return SimpleNamespace(returncode=0, stdout="", stderr="")

        ok_res = sync_offsite_backup.sync_offsite_backups(
            backup_dir="/tmp",
            rclone_bin="/usr/bin/rclone",
            run_fn=fake_run_ok,
        )
        self.assertEqual(ok_res["status"], "ok")
        self.assertEqual(ok_res["remote"], "r2crypt")
        self.assertTrue(any("delete" in c and "--min-age" in c for c in calls))

    def test_daily_backup_sh_fails_on_mariadb_error_and_truncated_dump_without_empty_gz(self) -> None:
        script_path = str(REPO_ROOT / "scripts" / "daily_backup.sh")
        with tempfile.TemporaryDirectory() as tmpdir:
            tmp = Path(tmpdir)
            backup_dir = tmp / "backups"
            bin_dir = tmp / "bin"
            bin_dir.mkdir(parents=True, exist_ok=True)
            fake_docker = bin_dir / "docker"
            # Case 1: mariadb-dump fails inside container (e.g. bad password / exit 1)
            fake_docker.write_text("#!/bin/bash\nexit 1\n", encoding="utf-8")
            fake_docker.chmod(0o755)

            env = {
                **os.environ,
                "BACKUP_DIR": str(backup_dir),
                "TMP_DIR": str(backup_dir / ".tmp"),
                "DOCKER_BIN": str(fake_docker),
                "MEMOS_DB": str(tmp / "missing_memos.db"),
                "AIGATEWAY_DB": str(tmp / "missing_ai.db"),
                "KUMA_DB": str(tmp / "missing_kuma.db"),
                "MAGPIE_PARENT": str(tmp / "missing_magpie"),
                "VAULTWARDEN_DIR": str(tmp / "missing_vw"),
                "SYNC_OFFSITE_SCRIPT": str(tmp / "missing_sync.py"),
            }
            proc_fail = subprocess.run(["bash", script_path], env=env, capture_output=True, text=True, check=False)
            self.assertNotEqual(proc_fail.returncode, 0)
            self.assertEqual(list(backup_dir.glob("*.gz")), [], "失败后不得遗留 20B 空 .gz 文件")
            self.assertEqual([p for p in backup_dir.glob("*.tmp") if p.is_file()], [])

            # Case 2: docker exits 0 and compressed payload >= 1024B, but dump lacks 'Dump completed' footer
            fake_docker.write_text(
                "#!/bin/bash\n"
                "python3 -c 'import hashlib; print(\"\\n\".join(hashlib.sha256(str(i).encode()).hexdigest() for i in range(60)))'\n",
                encoding="utf-8",
            )
            fake_docker.chmod(0o755)
            proc_trunc = subprocess.run(["bash", script_path], env=env, capture_output=True, text=True, check=False)
            self.assertNotEqual(proc_trunc.returncode, 0)
            self.assertIn("Dump completed", proc_trunc.stderr)
            self.assertEqual(list(backup_dir.glob("*.gz")), [], "缺少 Dump completed 标记不得落盘")

            # Case 3: valid MariaDB dump + valid SQLite DBs -> succeeds & atomic outputs present
            fake_docker.write_text(
                "#!/bin/bash\n"
                "python3 -c 'import hashlib; print(\"\\n\".join(hashlib.sha256(str(i).encode()).hexdigest() for i in range(60))); print(\"-- Dump completed on 2026-12-14\")'\n",
                encoding="utf-8",
            )
            fake_docker.chmod(0o755)
            raw_memos = tmp / "memos_prod.db"
            conn = sqlite3.connect(raw_memos)
            conn.execute("CREATE TABLE memo(id INTEGER PRIMARY KEY, body TEXT);")
            import hashlib
            for idx in range(120):
                conn.execute("INSERT INTO memo(body) VALUES (?)", (hashlib.sha256(f"note-{idx}".encode()).hexdigest(),))
            conn.commit()
            conn.close()
            noop_sync = tmp / "noop_sync.py"
            noop_sync.write_text("import sys\nsys.exit(0)\n", encoding="utf-8")
            env["MEMOS_DB"] = str(raw_memos)
            env["SYNC_OFFSITE_SCRIPT"] = str(noop_sync)

            proc_ok = subprocess.run(["bash", script_path], env=env, capture_output=True, text=True, check=False)
            self.assertEqual(proc_ok.returncode, 0, msg=proc_ok.stderr)
            self.assertEqual(len(list(backup_dir.glob("halo_backup_*.sql.gz"))), 1)
            self.assertEqual(len(list(backup_dir.glob("vikunja_backup_*.sql.gz"))), 1)
            self.assertEqual(len(list(backup_dir.glob("memos_backup_*.db.gz"))), 1)
            self.assertEqual([p for p in backup_dir.glob("*.tmp") if p.is_file()], [])

            # Case 4: missing offsite sync script must fail closed instead of silently skipping
            env_missing_sync = dict(env)
            env_missing_sync["SYNC_OFFSITE_SCRIPT"] = str(tmp / "missing_sync.py")
            proc_missing = subprocess.run(["bash", script_path], env=env_missing_sync, capture_output=True, text=True, check=False)
            self.assertNotEqual(proc_missing.returncode, 0)
            self.assertIn("Offsite sync script missing", proc_missing.stderr)

    def test_backup_verify_stale_age_and_kuma_daily_report_alerts(self) -> None:
        now_epoch = 1797240000
        stale_epoch = now_epoch - int(9.5 * 86400)
        with tempfile.TemporaryDirectory() as tmpdir:
            verify_path = Path(tmpdir) / "backup_verify.json"
            verify_path.write_text(
                json.dumps({"checked_epoch": stale_epoch, "checked_at": "2026-12-04 04:30", "passed": True, "passed_count": 7, "total_count": 7}),
                encoding="utf-8",
            )
            payload = generate_ops_health.build_ops_health_payload(
                backup_dir=tmpdir,
                now_epoch=now_epoch,
                history_path=str(Path(tmpdir) / "disk_history.json"),
                verify_status_path=str(verify_path),
                target_date=datetime(2026, 12, 14, 16, 0, 0),
            )
            self.assertTrue(payload["backup_verify"]["stale"])
            self.assertGreater(payload["backup_verify"]["age_days"], 9.0)

        if kuma_daily_report is None:
            return
        lines, has_down = kuma_daily_report.format_report_markdown(
            monitors=[{"name": "Blog", "latest_status": 1, "uptime_pct": 100.0, "avg_ping": 120, "cert_days": 60}],
            sys_info={
                "load": "0.50 / 0.40",
                "mem": "1.8G / 3.8G (47.0%)",
                "disk": "8.2G / 29.9G (27.4%)",
                "data_disk": "9.4G / 29.4G (32.0%)",
                "backup_count": 7,
                "backup_total": 7,
                "missing_backups": [],
                "offsite_status": {"configured": False, "status": "unconfigured"},
                "verify_status": {"checked_epoch": stale_epoch, "checked_at": "2026-12-04 04:30", "passed": True, "passed_count": 7, "total_count": 7},
                "banned_count": "0",
            },
            now_epoch=now_epoch,
        )
        rendered = "\n".join(lines)
        self.assertFalse(has_down)
        self.assertIn("存在待处理项", rendered)
        self.assertIn("异地冷备未启用", rendered)
        self.assertIn("周检过期", rendered)

    def test_multi_tenant_vanblog_backup_discovery_and_verification(self) -> None:
        with tempfile.TemporaryDirectory() as tmpdir:
            tmp_path = Path(tmpdir)
            backup_dir = tmp_path / "backups"
            backup_dir.mkdir()
            tenants_dir = tmp_path / "apps"
            for tenant in ("demo_tenant_c", "demo_tenant_b"):
                db_dir = tenants_dir / f"vanblog-{tenant}" / "data"
                db_dir.mkdir(parents=True)
                (db_dir / "vanblog.db").write_bytes(b"sqlite-placeholder")

            # 创建全部 8 个核心库当日占位备份
            date_compact = "20261222"
            ts = f"{date_compact}_033000"
            for prefix, _ in generate_ops_health.EXPECTED_BACKUPS:
                if prefix in ("halo", "vikunja"):
                    p = backup_dir / f"{prefix}_backup_{ts}.sql.gz"
                    with gzip.open(p, "wb") as gz:
                        gz.write(b"-- Dump completed on 2026-12-22\n" + b"x" * 2048)
                elif prefix == "magpie":
                    p = backup_dir / f"{prefix}_backup_{ts}.tar.gz"
                    import tarfile
                    with tarfile.open(p, "w:gz") as tf:
                        f = tmp_path / "cfg.txt"
                        f.write_text("ok" * 600, encoding="utf-8")
                        tf.add(f, arcname="cfg.txt")
                else:
                    p = backup_dir / f"{prefix}_backup_{ts}.db.gz"
                    db_raw = tmp_path / f"{prefix}.db"
                    conn = sqlite3.connect(str(db_raw))
                    conn.execute("CREATE TABLE t (id INTEGER PRIMARY KEY, v TEXT)")
                    conn.execute("INSERT INTO t (v) VALUES (?)", ("x" * 2048,))
                    conn.commit()
                    conn.close()
                    with open(db_raw, "rb") as src, gzip.open(p, "wb") as dst:
                        dst.write(src.read())

            # 仅备份 demo_tenant_c，故意缺失 demo_tenant_b -> ready_count 必须 < total_count
            demo_tenant_c_raw = tmp_path / "demo_tenant_c.db"
            conn = sqlite3.connect(str(demo_tenant_c_raw))
            conn.execute("CREATE TABLE t (id INTEGER PRIMARY KEY, v TEXT)")
            conn.execute("INSERT INTO t (v) VALUES (?)", ("y" * 2048,))
            conn.commit()
            conn.close()
            with open(demo_tenant_c_raw, "rb") as src, gzip.open(backup_dir / f"vanblog_tenant_demo_tenant_c_backup_{ts}.db.gz", "wb") as dst:
                dst.write(src.read())

            missing_summary = generate_ops_health.collect_daily_backups(
                backup_dir=str(backup_dir),
                target_date=datetime(2026, 12, 22, 10, 0, 0),
                min_size_bytes=10,
                tenants_dir=str(tenants_dir),
            )
            self.assertEqual(10, missing_summary["total_count"])
            self.assertEqual(9, missing_summary["ready_count"])
            self.assertEqual(2, len(missing_summary["tenant_backups"]))
            by_name = {item["name"]: item for item in missing_summary["tenant_backups"]}
            self.assertTrue(by_name["vanblog_tenant_demo_tenant_c"]["present"])
            self.assertFalse(by_name["vanblog_tenant_demo_tenant_b"]["present"])

            v_fail = verify_backups.run_backup_verification(
                backup_dir=str(backup_dir),
                tenants_dir=str(tenants_dir),
            )
            self.assertFalse(v_fail["passed"])
            self.assertIn("vanblog_tenant_demo_tenant_b", v_fail["failed_names"])

            # 补齐 demo_tenant_b 备份后 -> 全部 10/10 ready 且周检通过
            with open(demo_tenant_c_raw, "rb") as src, gzip.open(backup_dir / f"vanblog_tenant_demo_tenant_b_backup_{ts}.db.gz", "wb") as dst:
                dst.write(src.read())

            ok_summary = generate_ops_health.collect_daily_backups(
                backup_dir=str(backup_dir),
                target_date=datetime(2026, 12, 22, 10, 0, 0),
                min_size_bytes=10,
                tenants_dir=str(tenants_dir),
            )
            self.assertEqual(10, ok_summary["total_count"])
            self.assertEqual(10, ok_summary["ready_count"])

            v_ok = verify_backups.run_backup_verification(
                backup_dir=str(backup_dir),
                tenants_dir=str(tenants_dir),
            )
            self.assertTrue(v_ok["passed"])
            self.assertEqual(10, v_ok["passed_count"])
            self.assertEqual(10, v_ok["total_count"])


if __name__ == "__main__":
    unittest.main()
