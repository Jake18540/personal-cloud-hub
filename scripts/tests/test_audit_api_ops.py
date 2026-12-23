#!/usr/bin/env python3
"""Unit tests for scripts/audit_api_ops.py."""

from datetime import datetime, timezone
from pathlib import Path
import sys
import tempfile
import unittest
from unittest import mock

SCRIPTS_DIR = Path(__file__).resolve().parents[1]
if str(SCRIPTS_DIR) not in sys.path:
    sys.path.insert(0, str(SCRIPTS_DIR))

import audit_api_ops  # noqa: E402


class AuditApiOpsTest(unittest.TestCase):
    def test_detects_auth_failure_and_bulk_delete_bursts(self) -> None:
        now = datetime(2026, 12, 17, 12, 0, 0, tzinfo=timezone.utc)
        ts_recent = "2026-12-17T11:55:00+00:00"
        ts_stale = "2026-12-17T10:00:00+00:00"

        lines = [
            f"{ts_stale}\t1.2.3.4\tDELETE\t/api/v1/tasks/1\t200\t0\t0.01\tver=1.5.14\tcode=125\tua=Hub",
        ]
        for idx in range(10):
            lines.append(f"{ts_recent}\t9.9.9.9\tGET\t/api/v1/tasks\t401\t64\t0.01\tver=\tcode=\tua=curl")
        for idx in range(5):
            lines.append(f"{ts_recent}\t8.8.8.8\tDELETE\t/api/v1/tasks/{idx}\t200\t12\t0.02\tver=1.5.15\tcode=126\tua=Hub")
        lines.append(f"{ts_recent}\t7.7.7.7\tGET\t/api/v1/tasks\t426\t90\t0.00\tver=1.5.14\tcode=125\tua=Hub")

        report = audit_api_ops.analyze_audit_lines(lines, now=now, window_minutes=15)
        self.assertFalse(report["healthy"])
        alert_types = {a["type"] for a in report["alerts"]}
        self.assertIn("auth_failure_burst", alert_types)
        self.assertIn("bulk_delete_anomaly", alert_types)
        self.assertEqual(report["retired_client_hits"].get("7.7.7.7"), 1)

    def test_main_writes_atomic_report_when_log_missing(self) -> None:
        with tempfile.TemporaryDirectory() as tmpdir:
            out_path = Path(tmpdir) / "api_audit_alert.json"
            with mock.patch.object(
                sys,
                "argv",
                ["audit_api_ops.py", "--log-path", str(Path(tmpdir) / "missing.log"), "--output", str(out_path)],
            ):
                rc = audit_api_ops.main()
            self.assertEqual(rc, 0)
            self.assertTrue(out_path.is_file())


if __name__ == "__main__":
    unittest.main()
