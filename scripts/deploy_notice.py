#!/usr/bin/env python3
"""
LiuKoushuiHub 客户端动态公告发布管理工具
用于一键向 VPS (OpenResty) 发布、更新或撤回远程公告，无需重新打包客户端。

用法示例:
  1. 查看当前线上公告:
     python3 deploy_notice.py --status

  2. 撤回/下线所有公告:
     python3 deploy_notice.py --clear

  3. 快速发布一条新版本维护/升级公告:
     python3 deploy_notice.py --title "🎉 随手日记永久免登升级" \
       --content "新版已全面启用永久凭据 (PAT) 机制，重新登录一次即可永久保持在线！" \
       --action-text "前往日记页" --action-url "hub://tab/memos"
"""

import argparse
import hashlib
import json
import os
import re
import ssl
import subprocess
import sys
import tempfile
import urllib.request
from typing import List, Optional

NOTICE_URL = "https://example.com/app/notice.json"
REMOTE_PATH = "/data/hub/openresty/html/app/notice.json"


def sanitize_notice_content(content: str) -> str:
    """
    清洗公告正文内容，自动解决 \\r\\n、\\n 字面量转义问题与用户手误输入的 /n 换行符。
    保护 URL 路径中的斜杠不被破坏。
    """
    if not content:
        return ""

    urls = []

    def save_url(m):
        urls.append(m.group(0))
        return f"__URL_PLACEHOLDER_{len(urls)-1}__"

    # 1. 暂存所有 HTTP/HTTPS URL，防止路径被误替换
    text = re.sub(r'https?://[^\s]+', save_url, content)

    # 2. 转换字面量转义换行符 \\r\\n, \\n, \r\n 为标准真换行符 \n
    text = text.replace("\\r\\n", "\n").replace("\\n", "\n").replace("\r\n", "\n")

    # 3. 兼容处理误打入的 /n 换行符（匹配 /n 且后面不是字母、数字或下划线，避免破坏如 /nginx、/opt 等路径）
    text = re.sub(r'/n(?![a-zA-Z0-9_])', "\n", text)

    # 4. 还原 URL
    for i, u in enumerate(urls):
        text = text.replace(f"__URL_PLACEHOLDER_{i}__", u)

    return text


def compute_notice_id(
    *,
    title: str,
    content: str,
    notice_type: str,
    frequency: str,
    action_url: str,
    min_version: Optional[int],
    max_version: Optional[int],
) -> str:
    """Generate a deterministic, content-based notice ID for deployment idempotency."""
    canonical = json.dumps(
        {
            "title": title,
            "content": content,
            "type": notice_type,
            "frequency": frequency,
            "actionUrl": action_url or "",
            "minVersionCode": min_version,
            "maxVersionCode": max_version,
        },
        ensure_ascii=False,
        sort_keys=True,
    )
    digest = hashlib.sha256(canonical.encode("utf-8")).hexdigest()[:12]
    return f"notice_{digest}"


def merge_notices(
    existing_notices: List[dict],
    new_notice: dict,
    *,
    replace: bool = False,
    replace_title_prefix: Optional[str] = None,
) -> List[dict]:
    """Merge a new notice into existing notices without silently clobbering unrelated notices."""
    if replace:
        return [new_notice]

    new_id = new_notice.get("id")
    filtered = []
    for item in existing_notices:
        if not isinstance(item, dict):
            continue
        if item.get("id") == new_id:
            continue
        if replace_title_prefix and str(item.get("title", "")).startswith(replace_title_prefix):
            continue
        filtered.append(item)
    return [new_notice] + filtered


def fetch_online_notice() -> dict:
    """Fetch existing notice.json via HTTPS, falling back to SSH read if HTTP is unreachable."""
    try:
        ctx = ssl.create_default_context()
        req = urllib.request.Request(NOTICE_URL, headers={"User-Agent": "LiuKoushui-NoticeTool"})
        with urllib.request.urlopen(req, timeout=5, context=ctx) as res:
            parsed = json.loads(res.read().decode("utf-8"))
            if isinstance(parsed, dict):
                return parsed
    except Exception as http_err:
        try:
            out = subprocess.check_output(
                ["ssh", "vps", f"cat {REMOTE_PATH}"],
                stderr=subprocess.PIPE,
                text=True,
                timeout=8,
            )
            parsed = json.loads(out)
            if isinstance(parsed, dict):
                return parsed
        except Exception as ssh_err:
            return {"error": f"http={http_err}; ssh={ssh_err}", "notices": []}
    return {"error": "Invalid JSON payload", "notices": []}


def upload_notice_to_vps(notice_dict: dict) -> None:
    """Write notice JSON to a secure temp file and atomically swap it on VPS via /tmp stage + sudo mv -f."""
    local_temp = None
    stage_tmp = f"/tmp/notice.json.tmp.{os.getpid()}"
    remote_tmp = f"{REMOTE_PATH}.tmp.{os.getpid()}"
    try:
        with tempfile.NamedTemporaryFile(mode="w", encoding="utf-8", suffix=".json", delete=False) as tf:
            json.dump(notice_dict, tf, ensure_ascii=False, indent=2)
            local_temp = tf.name

        subprocess.check_call(["scp", local_temp, f"vps:{stage_tmp}"])
        subprocess.check_call([
            "ssh",
            "vps",
            f"sudo cp -f {stage_tmp} {remote_tmp} && sudo chmod 644 {remote_tmp} && sudo mv -f {remote_tmp} {REMOTE_PATH} && rm -f {stage_tmp}",
        ])
        print("✅ 公告文件已成功同步至 VPS 网站根目录！")
        print(f"👉 在线直链: {NOTICE_URL}")
    finally:
        if local_temp and os.path.exists(local_temp):
            try:
                os.unlink(local_temp)
            except OSError:
                pass


def main():
    parser = argparse.ArgumentParser(description="LiuKoushuiHub 动态公告发布管理工具")
    parser.add_argument("--status", action="store_true", help="查看当前线上公告内容")
    parser.add_argument("--clear", action="store_true", help="下线/清空所有线上公告")
    parser.add_argument("--yes", action="store_true", help="跳过 --clear 的二次确认")
    parser.add_argument("--replace", action="store_true", help="全量覆盖线上 notices（默认追加/去重保留其他公告）")
    parser.add_argument("--replace-title-prefix", help="合并发布时，替换具有指定标题前缀的旧公告")
    parser.add_argument("--id", help="可选指定公告 ID（默认按公告内容生成幂等 SHA-256 ID）")
    parser.add_argument("--file", help="指定外部 JSON 文件发布")
    parser.add_argument("--title", help="公告标题")
    parser.add_argument("--content", help="公告正文内容 (支持 Markdown)")
    parser.add_argument("--image", help="可选横幅图片 URL")
    parser.add_argument("--type", default="DIALOG", choices=["DIALOG", "BOTTOM_SHEET", "BANNER"], help="展示样式")
    parser.add_argument("--frequency", default="ONCE", choices=["ONCE", "ONCE_PER_DAY", "ONCE_PER_VERSION", "ALWAYS"], help="频次控制策略")
    parser.add_argument("--action-text", default="我知道了", help="主按钮文案")
    parser.add_argument("--action-url", default="", help="按钮跳转动作 (如 hub://tab/memos 或 https://...)")
    parser.add_argument("--min-version", type=int, help="最低生效版本号 (versionCode)")
    parser.add_argument("--max-version", type=int, help="最高生效版本号 (versionCode)")

    args = parser.parse_args()

    if args.status:
        data = fetch_online_notice()
        print("=== 当前线上公告状态 ===")
        print(json.dumps(data, ensure_ascii=False, indent=2))
        return

    if args.clear:
        current = fetch_online_notice()
        if "error" in current and not args.yes:
            print(f"❌ 无法读取当前线上公告状态 ({current['error']})，请确认后追加 --yes 强制清空。", file=sys.stderr)
            sys.exit(1)
        existing_notices = current.get("notices", [])
        if existing_notices and not args.yes:
            titles = ", ".join(str(n.get("title", n.get("id", "未命名"))) for n in existing_notices)
            print(f"⚠️ 当前线上共有 {len(existing_notices)} 条公告: {titles}")
            if sys.stdin.isatty():
                confirm = input("确认下线并清空全部线上公告？[y/N]: ").strip().lower()
                if confirm not in ("y", "yes"):
                    print("❎ 已取消清空操作。")
                    sys.exit(1)
            else:
                print("❌ 非交互模式下清空已有公告必须显式传入 --yes。", file=sys.stderr)
                sys.exit(1)

        empty_data = {
            "version": 1,
            "notices": []
        }
        upload_notice_to_vps(empty_data)
        print("🗑️ 所有线上公告已成功下线清空。")
        return

    if args.file:
        with open(args.file, "r", encoding="utf-8") as f:
            data = json.load(f)
        for n in data.get("notices", []):
            if "content" in n:
                n["content"] = sanitize_notice_content(n["content"])
        upload_notice_to_vps(data)
        return

    if not args.title or not args.content:
        print("💡 请提供 --title 和 --content，或者指定 --status 查看状态、--clear 下线公告。")
        parser.print_help()
        sys.exit(1)

    clean_content = sanitize_notice_content(args.content)
    notice_id = args.id or compute_notice_id(
        title=args.title,
        content=clean_content,
        notice_type=args.type,
        frequency=args.frequency,
        action_url=args.action_url,
        min_version=args.min_version,
        max_version=args.max_version,
    )

    filter_dict = {
        "platforms": ["ANDROID"]
    }
    if args.min_version is not None:
        filter_dict["minVersionCode"] = args.min_version
    if args.max_version is not None:
        filter_dict["maxVersionCode"] = args.max_version

    actions = []
    if args.action_url:
        actions.append({
            "text": args.action_text,
            "actionType": "NAVIGATE_PAGE" if args.action_url.startswith("hub://") else "OPEN_URL",
            "actionUrl": args.action_url,
            "isPrimary": True
        })
        actions.append({
            "text": "关闭",
            "actionType": "DISMISS",
            "actionUrl": "",
            "isPrimary": False
        })
    else:
        actions.append({
            "text": args.action_text,
            "actionType": "DISMISS",
            "actionUrl": "",
            "isPrimary": True
        })

    notice_item = {
        "id": notice_id,
        "priority": 100,
        "type": args.type,
        "title": args.title,
        "content": clean_content,
        "imageUrl": args.image,
        "frequency": args.frequency,
        "filter": filter_dict,
        "actions": actions
    }

    existing_notices = []
    config_version = 1
    if not args.replace:
        current = fetch_online_notice()
        if "error" in current:
            print(
                f"❌ 读取当前线上公告失败 ({current['error']})，为避免静默覆盖其他公告已中止；若确定覆盖请传入 --replace。",
                file=sys.stderr,
            )
            sys.exit(1)
        existing_notices = current.get("notices", [])
        try:
            config_version = int(current.get("version") or 1)
        except (TypeError, ValueError):
            config_version = 1

    merged_notices = merge_notices(
        existing_notices,
        notice_item,
        replace=args.replace,
        replace_title_prefix=args.replace_title_prefix,
    )

    config = {
        "version": config_version,
        "notices": merged_notices,
    }

    print(f"🚀 正在发布公告: {args.title} (ID: {notice_id}，当前总有效公告数: {len(merged_notices)})")
    upload_notice_to_vps(config)
    print("🎉 公告发布成功！客户端打开时将自动加载呈现。")


if __name__ == "__main__":
    main()
