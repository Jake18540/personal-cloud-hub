#!/usr/bin/env python3
"""Unit tests for verify_release_smoke.py (#7 / Issue 98 Release smoke gate)."""

from pathlib import Path
import sys
import tempfile
import unittest
import zipfile

REPO_ROOT = Path(__file__).resolve().parents[2]
APP_SCRIPTS_DIR = REPO_ROOT / "LiukoushuiHub" / "scripts"
if str(APP_SCRIPTS_DIR) not in sys.path:
    sys.path.insert(0, str(APP_SCRIPTS_DIR))

import verify_release_smoke  # noqa: E402


class VerifyReleaseSmokeTest(unittest.TestCase):
    def _build_fake_release_artifacts(
        self,
        tmpdir: str,
        omit_class: str | None = None,
        extra_dex_bytes: bytes = b"",
    ) -> tuple[str, str]:
        apk_path = Path(tmpdir) / "app-release.apk"
        mapping_path = Path(tmpdir) / "mapping.txt"

        mapping_lines = []
        for cls_name in verify_release_smoke.REQUIRED_R8_CLASSES:
            if cls_name == omit_class:
                continue
            mapping_lines.append(f"{cls_name} -> a.b.c:")
        mapping_path.write_text("\n".join(mapping_lines) + "\n", encoding="utf-8")

        with zipfile.ZipFile(apk_path, "w") as zf:
            zf.writestr("AndroidManifest.xml", b"<manifest/>")
            zf.writestr("res/xml/file_paths.xml", b"<paths/>")
            zf.writestr("classes.dex", b"dex\n035\x00" + extra_dex_bytes)

        return str(apk_path), str(mapping_path)

    def test_proguard_keeps_dao_interfaces_for_dynamic_dao_proxy(self) -> None:
        """v1.6.12 登录闪退回归：R8 单实现去虚化会 check-cast TodoDao_Impl，必须 keep DAO 接口。"""
        rules = (REPO_ROOT / "LiukoushuiHub" / "app" / "proguard-rules.pro").read_text(encoding="utf-8")
        self.assertIn("-keep interface online.liukoushuiblog.hub.core.database.*Dao", rules)

    def test_valid_release_apk_and_mapping_pass(self) -> None:
        with tempfile.TemporaryDirectory() as tmpdir:
            apk_path, mapping_path = self._build_fake_release_artifacts(tmpdir)
            verify_release_smoke.verify_release_apk_artifacts(apk_path, mapping_path)

    def test_agp_shortened_file_paths_resource_passes_and_missing_arsc_fails(self) -> None:
        with tempfile.TemporaryDirectory() as tmpdir:
            apk_path = Path(tmpdir) / "app-shortened.apk"
            mapping_path = Path(tmpdir) / "mapping.txt"
            mapping_path.write_text(
                "".join(f"{cls} -> a.b:\n" for cls in verify_release_smoke.REQUIRED_R8_CLASSES),
                encoding="utf-8",
            )
            with zipfile.ZipFile(apk_path, "w") as zf:
                zf.writestr("AndroidManifest.xml", b"<manifest/>")
                zf.writestr("resources.arsc", b"file_paths")
                zf.writestr("res/8K.xml", "apk_updates\x00camera_photos".encode("utf-16le"))
                zf.writestr("classes.dex", b"dex\n035\x00")
            verify_release_smoke.verify_release_apk_artifacts(str(apk_path), str(mapping_path))

            apk_missing = Path(tmpdir) / "app-missing-paths.apk"
            with zipfile.ZipFile(apk_missing, "w") as zf:
                zf.writestr("AndroidManifest.xml", b"<manifest/>")
                zf.writestr("resources.arsc", b"other_res")
                zf.writestr("res/8K.xml", b"unrelated")
                zf.writestr("classes.dex", b"dex\n035\x00")
            with self.assertRaises(AssertionError):
                verify_release_smoke.verify_release_apk_artifacts(str(apk_missing), str(mapping_path))

    def test_missing_r8_serializer_fails_closed(self) -> None:
        with tempfile.TemporaryDirectory() as tmpdir:
            apk_path, mapping_path = self._build_fake_release_artifacts(
                tmpdir,
                omit_class="online.liukoushuiblog.hub.data.model.OpsRemoteHealthDto$$serializer",
            )
            with self.assertRaises(AssertionError):
                verify_release_smoke.verify_release_apk_artifacts(apk_path, mapping_path)

    def test_cleartext_ip_in_release_dex_fails_closed(self) -> None:
        with tempfile.TemporaryDirectory() as tmpdir:
            apk_path, mapping_path = self._build_fake_release_artifacts(
                tmpdir,
                extra_dex_bytes=b"http://203.0.113.10/app/version.json",
            )
            with self.assertRaises(AssertionError):
                verify_release_smoke.verify_release_apk_artifacts(apk_path, mapping_path)


if __name__ == "__main__":
    unittest.main()
