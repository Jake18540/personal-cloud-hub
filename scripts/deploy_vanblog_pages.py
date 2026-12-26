#!/usr/bin/env python3
"""把客户端下载页 / 门户页写入 VanBlog custom_pages（替代已下线的 Halo singlepage 部署）。

Deploy 流程（publish_app.sh 调用）：生成 HTML → scp 到 VPS → 用 sqlite 更新
vandblog.db 的 custom_pages（path=/download、/portal）→ 校验 HTTP 200 且包含页面标记。
"""
from __future__ import annotations

import argparse
import os
import subprocess
import sys
import tempfile
import time
import urllib.request
from pathlib import Path

HERE = Path(__file__).resolve().parent
if str(HERE) not in sys.path:
    sys.path.insert(0, str(HERE))

from create_app_page import build_app_page_html  # noqa: E402
from create_portal_page import build_portal_page_html  # noqa: E402
from build_vanblog_pages_md import build_download_markdown, build_portal_markdown  # noqa: E402

REMOTE = r'''
import datetime, sqlite3, sys
p = "/data/hub/apps/vanblog/data/vanblog.db"
now = datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%S.%fZ")
con = sqlite3.connect(p); cur = con.cursor()
for path, f, af in [("/download", "/tmp/vanblog_custom_download.html", "/tmp/vanblog_article_download.html"),
                     ("/portal", "/tmp/vanblog_custom_portal.html", "/tmp/vanblog_article_portal.html")]:
    html = open(f, "r", encoding="utf-8").read()
    cur.execute("UPDATE custom_pages SET html=?, updated_at=? WHERE path=?", (html, now, path))
    if cur.rowcount != 1: raise SystemExit("custom_page update failed: " + path)
    slug = path.strip("/")
    # 文章正文必须去缩进/空行（Markdown 否则把 HTML 当 code block 渲染）
    article_md = open(af, "r", encoding="utf-8").read()
    cur.execute("UPDATE articles SET content=?, updated_at=? WHERE pathname=?", (article_md, now, slug))
    if cur.rowcount != 1: raise SystemExit("hidden article update failed: " + slug)
con.commit(); con.close()
print("updated vanblog custom_pages + hidden articles: /download /portal")
'''


def _minify_for_markdown(html: str) -> str:
    """去每行前导缩进并删空行：否则 VanBlog 的 Markdown 渲染会把 HTML 当缩进 code block。"""
    return "\n".join(line.strip() for line in html.splitlines() if line.strip())


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--no-verify", action="store_true")
    a = ap.parse_args()
    with tempfile.TemporaryDirectory() as d:
        dp = Path(d) / "vanblog_custom_download.html"
        pp = Path(d) / "vanblog_custom_portal.html"
        app_html = build_app_page_html()
        portal_html = build_portal_page_html()
        dp.write_text(app_html, encoding="utf-8")
        pp.write_text(portal_html, encoding="utf-8")
        adp = Path(d) / "vanblog_article_download.html"
        app = Path(d) / "vanblog_article_portal.html"
        # 隐藏文章正文必须是 Markdown（HTML 会被 sanitize 成纯文本），由专用构建器生成
        adp.write_text(build_download_markdown(), encoding="utf-8")
        app.write_text(build_portal_markdown(), encoding="utf-8")
        subprocess.run(["scp", "-q", str(dp), str(pp), str(adp), str(app), "vps:/tmp/"], check=True)
    subprocess.run(["ssh", "vps", "sudo python3 - && docker restart vanblog >/dev/null"], input=REMOTE, text=True, check=True)
    expected_ver = os.environ.get("HUB_EXPECTED_VERSION", "").strip()
    if not a.no_verify:
        for url, marker in [("https://example.com/download", "立即下载"), ("https://example.com/portal", "服务入口")]:
            deadline = time.time() + 45
            ok = False
            while time.time() < deadline:
                try:
                    body = urllib.request.urlopen(url, timeout=15).read().decode("utf-8", "replace")
                    if marker in body and (not expected_ver or expected_ver in body):
                        ok = True
                        break
                except Exception:
                    pass
                time.sleep(2)
            if not ok:
                raise SystemExit(f"verify failed (not VanBlog custom page or stale cache): {url}")
            print("verified", url)
    print("✅ VanBlog 客户端下载页/门户页已更新")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
