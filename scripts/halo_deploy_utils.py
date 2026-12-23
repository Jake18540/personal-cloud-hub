#!/usr/bin/env python3
"""Shared helpers for safely deploying Halo SinglePages, Snapshots, MenuItems, and Counters."""

import argparse
import json
import os
import ssl
import subprocess
import sys
import tempfile
import time
import urllib.error
import urllib.request
from typing import Any, Callable, Iterable, Optional, Sequence, Tuple


def load_version_manifest(
    *,
    version_json_path: Optional[str] = None,
    version_url: str = "https://example.com/app/version.json",
    expected_version: Optional[str] = None,
    timeout: float = 5.0,
    prefer_url: bool = False,
) -> dict:
    """
    Load and validate version.json from local path (HUB_VERSION_JSON_PATH / /tmp/version.json)
    or online URL without silent hardcoded fallback. When prefer_url=True, skip local files.
    """
    candidate_path = (
        None
        if prefer_url
        else (version_json_path or os.environ.get("HUB_VERSION_JSON_PATH") or "/tmp/version.json")
    )
    data: Optional[dict] = None
    errors = []

    if candidate_path and os.path.exists(candidate_path):
        try:
            with open(candidate_path, "r", encoding="utf-8") as f:
                loaded = json.load(f)
            if isinstance(loaded, dict) and str(loaded.get("versionName", "")).strip():
                data = loaded
            else:
                errors.append(f"{candidate_path} 缺少有效的 versionName")
        except Exception as exc:
            errors.append(f"读取 {candidate_path} 失败: {exc}")

    if data is None and version_url:
        try:
            req = urllib.request.Request(
                version_url,
                headers={"User-Agent": "LiuKoushui-Page-Builder"},
            )
            with urllib.request.urlopen(req, timeout=timeout) as resp:
                loaded = json.loads(resp.read().decode("utf-8"))
            if isinstance(loaded, dict) and str(loaded.get("versionName", "")).strip():
                data = loaded
            else:
                errors.append(f"{version_url} 返回缺少有效的 versionName")
        except Exception as exc:
            errors.append(f"拉取 {version_url} 失败: {exc}")

    if not data:
        detail = "; ".join(errors) if errors else "未找到任何有效数据源"
        raise RuntimeError(f"version.json 不可得，中止页面构建/部署 ({detail})")

    version_name = str(data.get("versionName", "")).strip()
    try:
        version_code = int(data.get("versionCode"))
        file_size = int(data.get("fileSize"))
    except (TypeError, ValueError) as exc:
        raise RuntimeError(f"version.json 关键字段无效: {exc}") from exc

    if not version_name or version_code <= 0 or file_size <= 0:
        raise RuntimeError(
            f"version.json 字段不完整: versionName={version_name!r}, versionCode={version_code}, fileSize={file_size}"
        )

    expected = (expected_version if expected_version is not None else os.environ.get("HUB_EXPECTED_VERSION", "")).strip()
    if expected and version_name != expected:
        raise RuntimeError(f"version.json 版本不一致: 期望 {expected}, 实际 {version_name}")

    return data


def probe_service_status(
    url: str,
    *,
    timeout: float = 3.0,
    allow_protected_tls_error: bool = False,
) -> Tuple[str, str]:
    """
    Probe service HTTP availability and map to (status, status_text):
    - 2xx/3xx -> ("online", "正常运行")
    - 401/403 -> ("protected", "受控访问")
    - timeout / 5xx / unreachable -> ("degraded", "服务异常")
    """
    headers = {"User-Agent": "LiuKoushui-Portal-Probe"}

    def _attempt(method: str, ctx: Optional[ssl.SSLContext]) -> int:
        req = urllib.request.Request(url, headers=headers, method=method)
        with urllib.request.urlopen(req, timeout=timeout, context=ctx) as resp:
            return getattr(resp, "status", 200) or 200

    def _probe_with_fallback(ctx: Optional[ssl.SSLContext]) -> int:
        try:
            return _attempt("HEAD", ctx)
        except urllib.error.HTTPError as err:
            if err.code == 405:
                return _attempt("GET", ctx)
            raise

    try:
        code = _probe_with_fallback(None)
    except urllib.error.URLError as err:
        if allow_protected_tls_error and isinstance(getattr(err, "reason", None), ssl.SSLCertVerificationError):
            unverified = ssl._create_unverified_context()
            try:
                code = _probe_with_fallback(unverified)
            except urllib.error.HTTPError as inner_err:
                code = inner_err.code
            except Exception:
                return ("degraded", "服务异常")
        else:
            return ("degraded", "服务异常")
    except urllib.error.HTTPError as err:
        code = err.code
    except Exception:
        return ("degraded", "服务异常")

    if 200 <= code < 400:
        return ("protected", "受控访问") if allow_protected_tls_error else ("online", "正常运行")
    if code in (401, 403):
        return ("protected", "受控访问")
    return ("degraded", "服务异常")


def escape_sql(s: str) -> str:
    """Escape backslashes and single quotes for MariaDB SQL string literals."""
    return s.replace("\\", "\\\\").replace("'", "''")


def run_mysql_query(sql: str) -> str:
    """Execute SQL statements or queries against the Halo MariaDB container on VPS."""
    cmd = [
        "ssh",
        "vps",
        "docker exec -i 1Panel-mariadb-o6M2 sh -c 'mariadb -r -u root -p\"$MYSQL_ROOT_PASSWORD\" halo_mew38c'",
    ]
    proc = subprocess.Popen(
        cmd,
        stdin=subprocess.PIPE,
        stdout=subprocess.PIPE,
        stderr=subprocess.PIPE,
        text=True,
    )
    out, err = proc.communicate(input=sql)
    if proc.returncode != 0:
        raise RuntimeError(f"Database error: {err}")
    return out


def fetch_existing_extension(name: str) -> Tuple[Optional[dict], Optional[int]]:
    """Fetch existing Halo extension JSON payload and row version, or (None, None) if absent."""
    query = (
        "SELECT version, CAST(DATA AS CHAR(1048576) CHARACTER SET utf8mb4) "
        f"FROM extensions WHERE name = '{escape_sql(name)}' LIMIT 1;"
    )
    out = run_mysql_query(query)
    lines = [line for line in out.splitlines() if line.strip()]
    if len(lines) < 2:
        return None, None
    parts = lines[1].split("\t", 1)
    if len(parts) != 2:
        return None, None
    try:
        row_version = int(parts[0].strip())
    except ValueError:
        row_version = 1
    try:
        data = json.loads(parts[1])
    except json.JSONDecodeError as exc:
        raise RuntimeError(f"解析现有扩展记录 {name} JSON 失败，已中止覆盖以免重置元数据: {exc}") from exc
    return data, row_version


def fetch_primary_menu_data() -> Optional[dict]:
    """Fetch and parse `/registry/menus/primary` JSON DATA from Halo extensions."""
    data, _ = fetch_existing_extension("/registry/menus/primary")
    return data


def merge_existing_metadata(
    new_data: dict,
    existing_data: Optional[dict],
) -> dict:
    """Preserve original creationTimestamp/publishTime and advance Halo optimistic version."""
    merged = json.loads(json.dumps(new_data, ensure_ascii=False))
    if not existing_data:
        return merged

    existing_meta = existing_data.get("metadata") or {}
    new_meta = merged.setdefault("metadata", {})
    if existing_meta.get("creationTimestamp"):
        new_meta["creationTimestamp"] = existing_meta["creationTimestamp"]

    existing_ver = existing_meta.get("version")
    if isinstance(existing_ver, int) and existing_ver >= 1:
        new_meta["version"] = existing_ver + 1

    existing_spec = existing_data.get("spec") or {}
    new_spec = merged.get("spec")
    if isinstance(new_spec, dict) and existing_spec.get("publishTime") and "publishTime" in new_spec:
        new_spec["publishTime"] = existing_spec["publishTime"]

    return merged


def _build_upsert_sql(name: str, data_obj: dict) -> str:
    payload = escape_sql(json.dumps(data_obj, ensure_ascii=False))
    escaped_name = escape_sql(name)
    return (
        f"INSERT INTO extensions (name, DATA, version) "
        f"VALUES ('{escaped_name}', '{payload}', 1) "
        f"ON DUPLICATE KEY UPDATE DATA = VALUES(DATA), version = version + 1;"
    )


def build_halo_page_deploy_sql(
    *,
    page_id: str,
    snapshot_id: str,
    menu_item_id: str,
    singlepage_data: dict,
    snapshot_data: dict,
    counter_data: dict,
    menu_item_data: dict,
    primary_menu_data: Optional[dict],
    menu_insert_before: Optional[str] = None,
    existing_singlepage: Optional[dict] = None,
    existing_snapshot: Optional[dict] = None,
    existing_menu_item: Optional[dict] = None,
    require_primary_menu: bool = True,
) -> str:
    """
    Build transactional MariaDB SQL for Halo SinglePage deployment:
    - SinglePage / Snapshot / MenuItem preserve creationTimestamp and increment version on update.
    - Counter rows are ONLY inserted when missing (never REPLACE INTO / overwrite accumulated stats).
    - Fail closed when `/registry/menus/primary` is missing if `require_primary_menu=True`.
    - All statements execute inside a single START TRANSACTION ... COMMIT block.
    """
    if require_primary_menu and primary_menu_data is None:
        raise ValueError("未能读取 /registry/menus/primary 主菜单配置，拒绝静默跳过菜单更新")

    sp_name = f"/registry/content.halo.run/singlepages/{page_id}"
    sn_name = f"/registry/content.halo.run/snapshots/{snapshot_id}"
    cnt_name = f"/registry/metrics.halo.run/counters/singlepages.content.halo.run/{page_id}"
    mi_name = f"/registry/menuitems/{menu_item_id}"

    final_sp = merge_existing_metadata(singlepage_data, existing_singlepage)
    final_sn = merge_existing_metadata(snapshot_data, existing_snapshot)
    final_mi = merge_existing_metadata(menu_item_data, existing_menu_item)

    statements = ["START TRANSACTION;"]
    statements.append(_build_upsert_sql(sp_name, final_sp))
    statements.append(_build_upsert_sql(sn_name, final_sn))

    # Runtime counter must only initialize if missing; never overwrite accumulated visit/comment stats.
    cnt_payload = escape_sql(json.dumps(counter_data, ensure_ascii=False))
    escaped_cnt_name = escape_sql(cnt_name)
    statements.append(
        f"INSERT INTO extensions (name, DATA, version) "
        f"SELECT '{escaped_cnt_name}', '{cnt_payload}', 1 FROM DUAL "
        f"WHERE NOT EXISTS (SELECT 1 FROM extensions WHERE name = '{escaped_cnt_name}');"
    )

    statements.append(_build_upsert_sql(mi_name, final_mi))

    if primary_menu_data is not None:
        menu_copy = json.loads(json.dumps(primary_menu_data, ensure_ascii=False))
        current_items = menu_copy.setdefault("spec", {}).setdefault("menuItems", [])
        if menu_item_id not in current_items:
            if menu_insert_before and menu_insert_before in current_items:
                idx = current_items.index(menu_insert_before)
                current_items.insert(idx, menu_item_id)
            else:
                current_items.append(menu_item_id)
            pm_payload = escape_sql(json.dumps(menu_copy, ensure_ascii=False))
            statements.append(
                f"UPDATE extensions SET DATA = '{pm_payload}', version = version + 1 "
                f"WHERE name = '/registry/menus/primary';"
            )
            print("📌 已将菜单项追加至 primary 菜单列表")
        else:
            print("📌 primary 菜单已包含该菜单项")

    statements.append("COMMIT;")
    return "\n".join(statements)


def execute_sql_transactional(sql_content: str) -> None:
    """Write SQL to a temporary file cleanly, stream to VPS MariaDB, and remove the temp file."""
    tmp_path = None
    try:
        with tempfile.NamedTemporaryFile(mode="w", encoding="utf-8", suffix=".sql", delete=False) as tf:
            tf.write(sql_content)
            tmp_path = tf.name
        print(f"📝 生成 SQL 语句，文件大小: {len(sql_content)} 字符")
        with open(tmp_path, "r", encoding="utf-8") as rf:
            run_mysql_query(rf.read())
        print("✅ 数据库扩展记录写入成功！")
    finally:
        if tmp_path and os.path.exists(tmp_path):
            try:
                os.unlink(tmp_path)
            except OSError:
                pass


def _http_get_status(url: str, timeout: float = 5.0) -> Tuple[int, str]:
    req = urllib.request.Request(url, headers={"User-Agent": "LiuKoushui-HealthCheck"})
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            code = getattr(resp, "status", 200) or 200
            body = resp.read(4096).decode("utf-8", errors="replace")
            return code, body
    except urllib.error.HTTPError as err:
        return err.code, ""
    except Exception:
        return 0, ""


def restart_halo_and_wait_ready(
    check_urls: Sequence[str],
    *,
    expected_version: Optional[str] = None,
    version_url: str = "https://example.com/app/version.json",
    timeout_seconds: float = 120.0,
    poll_interval: float = 3.0,
    restart_fn: Optional[Callable[[], None]] = None,
    probe_fn: Optional[Callable[[str], int]] = None,
    sleep_fn: Callable[[float], None] = time.sleep,
) -> None:
    """Restart Halo container once and poll target URLs until all return HTTP 200."""
    print("🔄 正在重启 Halo 容器使新扩展与页面生效...")
    if restart_fn is not None:
        restart_fn()
    else:
        subprocess.run(["ssh", "vps", "docker restart 1Panel-halo-dLif"], check=True)
    print("✅ Halo 重启指令已下发，正在等待服务就绪与页面返回 HTTP 200...")

    def _probe(url: str) -> int:
        if probe_fn is not None:
            return probe_fn(url)
        code, _ = _http_get_status(url)
        return code

    deadline = time.monotonic() + timeout_seconds
    last_statuses = {u: 0 for u in check_urls}
    while True:
        last_statuses = {u: _probe(u) for u in check_urls}
        if all(code == 200 for code in last_statuses.values()):
            break
        if time.monotonic() >= deadline:
            summary = ", ".join(f"{u}={c}" for u, c in last_statuses.items())
            raise RuntimeError(f"Halo 重启后超时 ({timeout_seconds}s) 未全部返回 HTTP 200: {summary}")
        sleep_fn(poll_interval)

    if expected_version:
        manifest = load_version_manifest(version_url=version_url, expected_version=expected_version, prefer_url=True)
        print(f"✅ 线上 version.json 已验证为 v{manifest['versionName']} (code {manifest['versionCode']})")

    for u, code in last_statuses.items():
        print(f"✅ 页面就绪验证通过: {u} -> HTTP {code}")


def _main() -> int:
    parser = argparse.ArgumentParser(description="Halo SinglePage deploy & restart health utility")
    parser.add_argument("--restart-and-wait", action="store_true", help="Restart Halo once and poll URLs for HTTP 200")
    parser.add_argument("--check-url", action="append", default=[], help="URL to poll until HTTP 200")
    parser.add_argument("--expected-version", default=None, help="Verify remote version.json versionName matches")
    parser.add_argument("--timeout", type=float, default=120.0, help="Readiness timeout in seconds")
    args = parser.parse_args()

    if not args.restart_and_wait:
        parser.print_help()
        return 1

    urls = args.check_url or [
        "https://example.com/download",
        "https://example.com/portal",
    ]
    try:
        restart_halo_and_wait_ready(
            urls,
            expected_version=args.expected_version,
            timeout_seconds=args.timeout,
        )
        return 0
    except Exception as exc:
        print(f"❌ {exc}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    raise SystemExit(_main())
