#!/usr/bin/env python3
"""Safely generate version.json without inline heredoc string-literal escaping hazards."""

import argparse
import json
import os
import ssl
import sys
import urllib.error
import urllib.request
from pathlib import Path
from typing import Optional

DEFAULT_FALLBACK_CACHE = "/tmp/liukoushui_version_history_cache.json"


def _load_fallback_cache(cache_path: Optional[str]) -> Optional[dict]:
    if not cache_path:
        return None
    p = Path(cache_path)
    if not p.is_file():
        return None
    try:
        parsed = json.loads(p.read_text(encoding="utf-8"))
        if isinstance(parsed, dict) and isinstance(parsed.get("history"), list):
            return parsed
    except Exception:
        return None
    return None


def fetch_existing_version_json(
    version_url: str,
    *,
    retries: int = 3,
    fallback_cache_path: Optional[str] = DEFAULT_FALLBACK_CACHE,
) -> dict:
    """Fetch existing version.json fail-closed: only HTTP 404 yields empty history; errors use cache or abort."""
    ctx = ssl.create_default_context()
    req = urllib.request.Request(version_url, headers={"User-Agent": "LiuKoushui-Publisher"})

    last_exc: Optional[Exception] = None
    for _ in range(max(1, retries)):
        try:
            with urllib.request.urlopen(req, timeout=8, context=ctx) as response:
                parsed = json.loads(response.read().decode("utf-8"))
                if not isinstance(parsed, dict):
                    raise ValueError("Remote version.json is not a JSON object")
                return parsed
        except urllib.error.HTTPError as e:
            if e.code == 404:
                return {}
            last_exc = e
        except Exception as e:
            last_exc = e

    cached = _load_fallback_cache(fallback_cache_path)
    if cached is not None:
        print(
            f"⚠️ 无法回读线上 version.json ({last_exc})，已启用本地历史缓存: {fallback_cache_path}",
            file=sys.stderr,
        )
        return cached

    raise RuntimeError(
        f"Failed to fetch existing version.json from {version_url} ({last_exc}) and no valid local history cache found; aborting to avoid wiping changelog history"
    )


def build_version_payload(
    *,
    new_code: int,
    new_version: str,
    changelog: str,
    download_url: str,
    file_size: int,
    sha256_hash: str,
    publish_time: str,
    existing_data: Optional[dict] = None,
    source_commit: str = "",
    source_tag: str = "",
) -> dict:
    """Construct version.json dict preserving descending versionCode history without truncation."""
    old_history = list((existing_data or {}).get("history") or [])
    history = list(old_history)
    item = {
        "versionCode": new_code,
        "versionName": new_version,
        "changelog": changelog,
        "publishTime": publish_time,
    }
    existing_idx = next((i for i, h in enumerate(history) if h.get("versionCode") == new_code), None)
    if existing_idx is not None:
        history[existing_idx] = item
    else:
        history.insert(0, item)

    def _safe_version_code(entry: dict) -> int:
        try:
            return int(entry.get("versionCode") or 0)
        except (TypeError, ValueError):
            return 0

    history.sort(key=_safe_version_code, reverse=True)
    if len(history) < len(old_history):
        raise ValueError(
            f"History length regression detected: new={len(history)} < old={len(old_history)}"
        )

    payload = {
        "versionCode": new_code,
        "versionName": new_version,
        "changelog": changelog,
        "downloadUrl": download_url,
        "fileSize": file_size,
        "sha256": sha256_hash,
        "publishTime": publish_time,
        "history": history,
    }
    # #117：将 APK 与源码 commit / tag 绑定，便于下载者回溯与复现
    if source_commit.strip():
        payload["sourceCommit"] = source_commit.strip()
    if source_tag.strip():
        payload["sourceTag"] = source_tag.strip()
    return payload


def main() -> int:
    parser = argparse.ArgumentParser(description="Generate version.json safely from env/args")
    parser.add_argument("--output", required=True, help="Output path for generated version.json")
    parser.add_argument("--version-url", default="https://example.com/app/version.json")
    parser.add_argument("--fallback-cache", default=DEFAULT_FALLBACK_CACHE)
    parser.add_argument("--skip-fetch", action="store_true", help="Do not fetch remote version.json")
    args = parser.parse_args()

    required_env = ["NEW_CODE", "NEW_VERSION", "CHANGELOG", "TARGET_APK", "FILE_SIZE", "APK_SHA256", "CURRENT_TIME"]
    missing = [key for key in required_env if not os.environ.get(key)]
    if missing:
        print(f"❌ Missing required environment variables: {', '.join(missing)}", file=sys.stderr)
        return 1

    new_code = int(os.environ["NEW_CODE"])
    new_version = os.environ["NEW_VERSION"]
    changelog = os.environ["CHANGELOG"]
    target_apk = os.environ["TARGET_APK"]
    file_size = int(os.environ["FILE_SIZE"])
    sha256_hash = os.environ["APK_SHA256"]
    publish_time = os.environ["CURRENT_TIME"]
    download_url = f"https://example.com/app/{target_apk}"

    try:
        existing = (
            {}
            if args.skip_fetch
            else fetch_existing_version_json(
                args.version_url,
                fallback_cache_path=args.fallback_cache,
            )
        )
        payload = build_version_payload(
            new_code=new_code,
            new_version=new_version,
            changelog=changelog,
            download_url=download_url,
            file_size=file_size,
            sha256_hash=sha256_hash,
            publish_time=publish_time,
            existing_data=existing,
            source_commit=os.environ.get("SOURCE_COMMIT", ""),
            source_tag=os.environ.get("SOURCE_TAG", ""),
        )
    except Exception as e:
        print(f"❌ {e}", file=sys.stderr)
        return 1

    serialized = json.dumps(payload, ensure_ascii=False, indent=2)
    with open(args.output, "w", encoding="utf-8") as f:
        f.write(serialized)

    if args.fallback_cache and not args.skip_fetch:
        try:
            cache_p = Path(args.fallback_cache)
            cache_p.parent.mkdir(parents=True, exist_ok=True)
            cache_p.write_text(serialized, encoding="utf-8")
        except Exception:
            pass
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
