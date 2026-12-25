#!/usr/bin/env python3
"""Release R8 APK & runtime smoke verification gate (#7 / Issue 98).

Verifies:
1. R8 Release APK contains valid DEX/Manifest/file_paths.xml and zero cleartext IP fallback endpoints.
2. ProGuard/R8 mapping.txt & classes*.dex preserve all critical entrypoints, Workers, Receivers,
   Room database, and Kotlinx Serialization $$serializer classes.
3. Optional live ADB launch & logcat crash-free check when a physical device or AVD is connected.
"""

from __future__ import annotations

import argparse
import os
import subprocess
import sys
import time
import zipfile

APP_ID = "online.liukoushuiblog.hub"

REQUIRED_R8_CLASSES: tuple[str, ...] = (
    "online.liukoushuiblog.hub.MainActivity",
    "online.liukoushuiblog.hub.HubApplication",
    "online.liukoushuiblog.hub.core.database.AppDatabase",
    "online.liukoushuiblog.hub.core.sync.OfflineSyncWorker",
    "online.liukoushuiblog.hub.core.sync.OpsHealthAlertWorker",
    "online.liukoushuiblog.hub.core.notification.BootReceiver",
    "online.liukoushuiblog.hub.core.notification.TodoAlarmReceiver",
    "online.liukoushuiblog.hub.core.notification.TodoActionReceiver",
    "online.liukoushuiblog.hub.core.notification.TodoFocusActivity",
    "online.liukoushuiblog.hub.core.notification.FocusTimerCoordinator",
    "online.liukoushuiblog.hub.widget.TodoWidgetReceiver",
    "online.liukoushuiblog.hub.widget.QuickCaptureWidgetReceiver",
    "online.liukoushuiblog.hub.data.model.OpsRemoteHealthDto",
    "online.liukoushuiblog.hub.data.model.OpsRemoteHealthDto$$serializer",
    "online.liukoushuiblog.hub.data.model.AppUpdateInfo",
    "online.liukoushuiblog.hub.data.model.AppUpdateInfo$$serializer",
    "online.liukoushuiblog.hub.data.model.VikunjaTaskDto",
    "online.liukoushuiblog.hub.data.model.VikunjaTaskDto$$serializer",
    "online.liukoushuiblog.hub.data.model.MemoDto",
    "online.liukoushuiblog.hub.data.model.MemoDto$$serializer",
    "online.liukoushuiblog.hub.data.model.NoticeConfigResponse",
    "online.liukoushuiblog.hub.data.model.NoticeConfigResponse$$serializer",
    "online.liukoushuiblog.hub.core.security.HubServiceTokens",
    "online.liukoushuiblog.hub.core.security.HubServiceTokens$$serializer",
    "online.liukoushuiblog.hub.core.security.StoredVaultRecord",
    "online.liukoushuiblog.hub.core.security.StoredVaultRecord$$serializer",
    "online.liukoushuiblog.hub.data.model.VanBlogArticleDto",
    "online.liukoushuiblog.hub.data.model.VanBlogArticleDto$$serializer",
    "online.liukoushuiblog.hub.data.model.VanBlogDraftDto",
    "online.liukoushuiblog.hub.data.model.VanBlogDraftDto$$serializer",
    "online.liukoushuiblog.hub.data.model.VanBlogPublicMetaData",
    "online.liukoushuiblog.hub.data.model.VanBlogPublicMetaData$$serializer",
    "online.liukoushuiblog.hub.data.model.VanBlogAdminCommentListData",
    "online.liukoushuiblog.hub.data.model.VanBlogAdminCommentListData$$serializer",
    "online.liukoushuiblog.hub.core.agent.PendingActionCardPayload",
    "online.liukoushuiblog.hub.core.agent.PendingActionCardPayload$$serializer",
    "online.liukoushuiblog.hub.core.agent.AgentToolDefinition",
    "online.liukoushuiblog.hub.core.agent.AgentToolDefinition$$serializer",
    "ai.koog.http.client.ktor.KtorKoogHttpClient",
    "ai.koog.http.client.ktor.KtorKoogHttpClient$Factory",
    "ai.koog.prompt.executor.clients.openai.OpenAILLMClient",
    "io.github.oshai.kotlinlogging.KLogger",
)

FORBIDDEN_CLEARTEXT_URLS: tuple[bytes, ...] = (
    b"http://203.0.113.10",
    b"http://100.64.0.10",
    b"http://example.com",
    b"http://legacy.example.com",
)


def _class_to_dex_descriptor(class_name: str) -> bytes:
    return ("L" + class_name.replace(".", "/") + ";").encode("utf-8")


def _extract_mapping_classes(mapping_text: str) -> set[str]:
    classes: set[str] = set()
    for line in mapping_text.splitlines():
        if not line or line.startswith("#") or line.startswith(" "):
            continue
        if " -> " in line and line.rstrip().endswith(":"):
            original = line.split(" -> ", 1)[0].strip()
            if original:
                classes.add(original)
    return classes


def _has_axml_string(blob: bytes, text: str) -> bool:
    return text.encode("utf-8") in blob or text.encode("utf-16le") in blob


def _has_valid_file_paths_resource(zf: zipfile.ZipFile, entries: set[str]) -> bool:
    """Verify FileProvider file_paths XML survives AGP resource optimization/shrinking."""
    if "res/xml/file_paths.xml" in entries:
        return True
    if "resources.arsc" not in entries:
        return False
    arsc_blob = zf.read("resources.arsc")
    if not _has_axml_string(arsc_blob, "file_paths"):
        return False
    for name in entries:
        if name.startswith("res/") and name.endswith(".xml"):
            xml_blob = zf.read(name)
            if _has_axml_string(xml_blob, "apk_updates") and _has_axml_string(xml_blob, "camera_photos"):
                return True
    return False


def verify_release_apk_artifacts(apk_path: str, mapping_path: str | None = None) -> None:
    if not os.path.isfile(apk_path):
        raise AssertionError(f"Release APK missing: {apk_path}")

    with zipfile.ZipFile(apk_path, "r") as zf:
        entries = set(zf.namelist())
        if "AndroidManifest.xml" not in entries:
            raise AssertionError("Release APK missing AndroidManifest.xml")
        if not _has_valid_file_paths_resource(zf, entries):
            raise AssertionError("Release APK missing FileProvider file_paths XML resource")

        dex_names = sorted(n for n in entries if n.startswith("classes") and n.endswith(".dex"))
        if not dex_names:
            raise AssertionError("Release APK contains no classes*.dex")

        dex_blobs = [zf.read(name) for name in dex_names]

    joined_dex = b"\n".join(dex_blobs)
    for forbidden in FORBIDDEN_CLEARTEXT_URLS:
        if forbidden in joined_dex:
            raise AssertionError(f"Forbidden cleartext URL found in Release DEX: {forbidden.decode('utf-8')}")

    mapping_classes: set[str] = set()
    if mapping_path:
        if not os.path.isfile(mapping_path):
            raise AssertionError(f"R8 mapping.txt missing: {mapping_path}")
        with open(mapping_path, "r", encoding="utf-8", errors="ignore") as fh:
            mapping_classes = _extract_mapping_classes(fh.read())

    missing_classes: list[str] = []
    for cls_name in REQUIRED_R8_CLASSES:
        in_dex = _class_to_dex_descriptor(cls_name) in joined_dex
        in_mapping = cls_name in mapping_classes
        if not in_dex and not in_mapping:
            missing_classes.append(cls_name)

    if missing_classes:
        raise AssertionError(
            "R8 stripped required Release classes/serializers:\n  - " + "\n  - ".join(missing_classes)
        )


def run_adb_smoke_if_connected(apk_path: str) -> None:
    try:
        devices_proc = subprocess.run(
            ["adb", "devices"],
            capture_output=True,
            text=True,
            timeout=10,
            check=False,
        )
    except FileNotFoundError:
        print("ℹ️ [ADB Smoke] adb 未安装，跳过真机冷启并严格通过 R8 mapping/DEX 门禁")
        return

    online_serials: list[str] = []
    for raw_line in devices_proc.stdout.splitlines()[1:]:
        parts = raw_line.strip().split()
        if len(parts) >= 2 and parts[1] == "device":
            online_serials.append(parts[0])

    if not online_serials:
        print("ℹ️ [ADB Smoke] 未检测到在线真机/AVD，跳过真机冷启并严格通过 R8 mapping/DEX 门禁")
        return

    serial = online_serials[0]
    print(f"📱 [ADB Smoke] 检测到设备 {serial}，正在安装 Release APK 并执行冷启冒烟...")
    subprocess.run(["adb", "-s", serial, "install", "-r", apk_path], check=True, timeout=120)
    subprocess.run(["adb", "-s", serial, "shell", "am", "force-stop", APP_ID], check=False, timeout=10)
    subprocess.run(["adb", "-s", serial, "logcat", "-c"], check=False, timeout=10)
    subprocess.run(
        ["adb", "-s", serial, "shell", "am", "start", "-W", "-n", f"{APP_ID}/.MainActivity"],
        check=True,
        timeout=30,
    )
    time.sleep(3)
    pid_proc = subprocess.run(
        ["adb", "-s", serial, "shell", "pidof", APP_ID],
        capture_output=True,
        text=True,
        check=False,
        timeout=10,
    )
    if pid_proc.returncode != 0 or not pid_proc.stdout.strip():
        raise AssertionError(f"Release cold-start smoke failed: {APP_ID} process not running on {serial}")

    app_pid = pid_proc.stdout.strip().split()[0]
    log_proc = subprocess.run(
        ["adb", "-s", serial, "logcat", "-d", "-v", "brief"],
        capture_output=True,
        text=True,
        check=False,
        timeout=15,
    )
    if log_proc.returncode != 0:
        raise AssertionError(f"Release adb logcat failed (rc={log_proc.returncode}) on {serial}")
    for bad_marker in (
        "FATAL EXCEPTION",
        "ClassNotFoundException",
        "NoClassDefFoundError",
        "NoSuchMethodError",
        "VerifyError",
        "SerializationException",
    ):
        if bad_marker in log_proc.stdout:
            raise AssertionError(f"Release adb logcat detected {bad_marker} for {APP_ID} (pid={app_pid})")
    print(f"✅ [ADB Smoke] 设备 {serial} Release 冷启与日志零崩溃通过！(pid={app_pid})")


def main() -> int:
    parser = argparse.ArgumentParser(description="Verify Release APK R8 symbols, security, and optional ADB launch.")
    parser.add_argument("apk_path", help="Path to built app-release.apk")
    parser.add_argument("--mapping", default=None, help="Path to R8 mapping.txt")
    parser.add_argument("--adb-if-connected", action="store_true", help="Install & launch APK if adb device attached")
    args = parser.parse_args()

    verify_release_apk_artifacts(args.apk_path, mapping_path=args.mapping)
    print(f"✅ [R8 Smoke Gate] Release APK 关键入口/序列化器/Room/安全基线校验通过 ({len(REQUIRED_R8_CLASSES)} classes)")
    if args.adb_if_connected:
        run_adb_smoke_if_connected(args.apk_path)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
