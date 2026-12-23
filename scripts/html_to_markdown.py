#!/usr/bin/env python3
"""把 create_app_page / create_portal_page 生成的富 HTML 转成 Markdown。

VanBlog 的文章正文按 Markdown 渲染，HTML 里的 class 会被 sanitize 掉，页面会退化成
纯文字列表（截图里的样子）。所以隐藏文章（/post/download、/post/portal）写 Markdown，
渲染出来就是正常的 VanBlog 文章排版：标题、段落、列表、图片、链接。
"""
from __future__ import annotations

import re
from html.parser import HTMLParser

SKIP_TAGS = {"svg", "style", "script", "path", "polyline", "line", "circle", "rect", "g", "defs"}
BLOCK_TAGS = {"p", "div", "section", "header", "footer", "article", "li", "ul", "ol", "h1", "h2", "h3", "h4", "h5", "h6", "br", "tr", "td"}


class _Converter(HTMLParser):
    def __init__(self) -> None:
        super().__init__(convert_charrefs=True)
        self.out: list[str] = []
        self.skip_depth = 0
        self.link_stack: list[str] = []
        self.heading = 0
        self.in_list = 0
        self.list_item_open = False
        self.text_buf: list[str] = []

    # ---- helpers ----
    def _flush_text(self) -> None:
        if not self.text_buf:
            return
        text = re.sub(r"\s+", " ", "".join(self.text_buf)).strip()
        self.text_buf = []
        if not text:
            return
        if self.link_stack:
            text = f"[{text}]({self.link_stack[-1]})"
        self.out.append(text)

    def _newline(self, n: int = 1) -> None:
        self.out.append("\n" * n)

    # ---- parser callbacks ----
    def handle_starttag(self, tag, attrs):
        a = dict(attrs)
        if tag in SKIP_TAGS:
            self.skip_depth += 1
            return
        if self.skip_depth:
            return
        if tag in ("h1", "h2", "h3", "h4", "h5", "h6"):
            self._flush_text()
            self.heading = int(tag[1])
            self._newline(2)
            self.out.append("#" * self.heading + " ")
        elif tag == "img":
            self._flush_text()
            alt = (a.get("alt") or "").strip()
            src = (a.get("src") or "").strip()
            if src:
                self.out.append(f"![{alt}]({src})")
                self._newline(2)
        elif tag == "a":
            self._flush_text()
            href = (a.get("href") or "").strip()
            if href:
                self.link_stack.append(href)
        elif tag in ("ul", "ol"):
            self._flush_text()
            self.in_list += 1
            self._newline(2)
        elif tag == "li":
            self._flush_text()
            self.list_item_open = True
            self._newline(1)
            self.out.append("- ")
        elif tag == "strong" or tag == "b":
            self._flush_text()
            self.out.append("**")
        elif tag in ("p", "div", "section", "header", "footer", "article"):
            self._flush_text()
        elif tag == "br":
            self._flush_text()
            self._newline(1)

    def handle_endtag(self, tag):
        if tag in SKIP_TAGS:
            self.skip_depth = max(0, self.skip_depth - 1)
            return
        if self.skip_depth:
            return
        if tag in ("h1", "h2", "h3", "h4", "h5", "h6"):
            self._flush_text()
            self.heading = 0
            self._newline(2)
        elif tag == "a":
            self._flush_text()
            if self.link_stack:
                self.link_stack.pop()
        elif tag in ("ul", "ol"):
            self._flush_text()
            self.in_list = max(0, self.in_list - 1)
            self._newline(2)
        elif tag == "li":
            self._flush_text()
            self.list_item_open = False
        elif tag in ("strong", "b"):
            self._flush_text()
            self.out.append("**")
        elif tag in ("p", "div", "section", "header", "footer", "article"):
            self._flush_text()
            self._newline(2)

    def handle_data(self, data):
        if self.skip_depth:
            return
        self.text_buf.append(data)

    def result(self) -> str:
        self._flush_text()
        text = "".join(self.out)
        text = re.sub(r"\n{3,}", "\n\n", text)
        text = re.sub(r"[ \t]+\n", "\n", text)
        text = re.sub(r"\n[ \t]+", "\n", text)
        text = re.sub(r"^\s+", "", text)
        return text.strip() + "\n"


def html_to_markdown(html: str) -> str:
    p = _Converter()
    p.feed(html)
    p.close()
    return p.result()


if __name__ == "__main__":
    import sys

    print(html_to_markdown(sys.stdin.read()))
