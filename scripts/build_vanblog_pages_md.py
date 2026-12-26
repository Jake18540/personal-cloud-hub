#!/usr/bin/env python3
"""生成 /download 与 /portal 两页的 VanBlog 文章 Markdown（正文按 Markdown 渲染，才是正常文章样式）。"""
from __future__ import annotations

import html
import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
if str(HERE) not in sys.path:
    sys.path.insert(0, str(HERE))

from halo_deploy_utils import load_version_manifest  # noqa: E402


def _esc(text: str) -> str:
    return html.escape(str(text), quote=True).replace("\n", " ").strip()


def _clean_changelog_lines(raw: str) -> list[str]:
    normalized = str(raw or "").replace("\\r\\n", "\n").replace("\\n", "\n")
    lines = []
    for line in normalized.splitlines():
        t = line.strip()
        if not t:
            continue
        if len(t) > 2 and t[0].isdigit() and t[1] in ".、 ":
            t = t[2:].strip()
        elif len(t) > 3 and t[0:2].isdigit() and t[2] in ".、 ":
            t = t[3:].strip()
        if t:
            lines.append(t)
    return lines


def _feature_card(title: str, desc: str, bullets: list[str]) -> str:
    items = "".join(f'<li style="margin:2px 0">{b}</li>' for b in bullets)
    return (
        '<div style="border:1px solid #e5e7eb;border-radius:14px;padding:16px;background:#fafbfc">'
        f'<p style="margin:0 0 8px;font-size:17px;font-weight:700">{title}</p>'
        f'<p style="margin:0 0 10px;font-size:14px;color:#57606a;line-height:1.6">{desc}</p>'
        f'<ul style="margin:0;padding-left:18px;font-size:14px;color:#57606a;line-height:1.7">{items}</ul>'
        '</div>'
    )


def build_download_markdown() -> str:
    data = load_version_manifest()
    version = str(data["versionName"]).strip()
    code = int(data["versionCode"])
    size_bytes = int(data["fileSize"])
    size_mb = f"{round(size_bytes / (1024 * 1024), 1)} MB"
    history = data.get("history", [])

    out: list[str] = []

    # 1) 头图 + 标题左右排列
    out.append('<div style="display:flex;align-items:center;gap:16px;margin:8px 0 18px">')
    out.append('<img src="/app/logo.png" alt="LiuKoushuiHub Logo" width="88" height="88" style="width:88px;height:88px;border-radius:16px;object-fit:cover;flex-shrink:0" />')
    out.append('<div>')
    out.append(f'<p style="margin:0;font-size:26px;font-weight:700;line-height:1.3">LiuKoushuiHub v{_esc(version)}</p>')
    out.append('<p style="margin:6px 0 0;color:#666">专为个人独立博客与云原生服务量身打造的 Android 全栈移动客户端。</p>')
    out.append('</div>')
    out.append('</div>')
    out.append("")

    # 2) 下载按钮（横向排列，不是竖排列表）
    out.append('<div style="display:flex;flex-wrap:wrap;gap:10px;margin:0 0 22px">')
    out.append(
        f'<a href="/app/LiuKoushui-{_esc(version)}.apk" download '
        'style="display:inline-flex;align-items:center;padding:11px 20px;border-radius:10px;'
        'background:#2563eb;color:#ffffff;font-weight:600;font-size:15px;text-decoration:none">'
        f'立即下载 v{_esc(version)}（{size_mb}）</a>'
    )
    out.append(
        '<a href="/app/LiuKoushui.apk" '
        'style="display:inline-flex;align-items:center;padding:11px 20px;border-radius:10px;'
        'border:1px solid #d0d7de;background:#ffffff;color:#1f2328;font-weight:600;font-size:15px;text-decoration:none">'
        '最新通用直链</a>'
    )
    out.append(
        '<a href="https://github.com/your-org/LiuKoushuiHub" '
        'style="display:inline-flex;align-items:center;padding:11px 20px;border-radius:10px;'
        'border:1px solid #d0d7de;background:#ffffff;color:#1f2328;font-weight:600;font-size:15px;text-decoration:none">'
        'GitHub 仓库</a>'
    )
    out.append('</div>')
    out.append("")

    # 3) 规格表
    out.append("## 技术规格")
    out.append("")
    out.append("| 项目 | 说明 |")
    out.append("| --- | --- |")
    out.append(f"| 当前版本 | v{_esc(version)}（Build {code}） |")
    out.append(f"| 安装包大小 | {size_mb}（{size_bytes:,} 字节） |")
    out.append("| 最低系统 | Android 8.0（API 26）及以上 |")
    out.append("| 技术栈 | Kotlin · Jetpack Compose · Material Design 3 |")
    out.append("| 网络 | OkHttp 智能连接池 · HTTP/2 Keep-Alive |")
    out.append("| 开源协议 | MIT License |")
    out.append("")

    # 4) 核心功能：两列卡片网格（内联 style 才不会被 sanitize 掉）
    out.append("## 核心功能")
    out.append("")
    cards = [
        _feature_card(
            "VanBlog 博客阅读",
            "持久连接池保活 + 本地缓存，后台切回秒级呈现博文；内置作者管理后台通道，随时发文管理。",
            ["全站强缓存与硬件加速渲染", "移动端随时发布与编辑文章", "深浅色主题自适应与沉浸式阅读"],
        ),
        _feature_card(
            "Vikunja 待办任务",
            "深度集成个人任务与看板管理，实时双向同步，随手记录灵感与日程。",
            ["看板视图与多项目分类", "到期提醒预警与优先级排序", "离线数据保护与本地即时响应"],
        ),
        _feature_card(
            "Memos 随手日记",
            "原生时间线与 #标签 解析，底部弹出式速记，碎片想法随想随发，支持本地离线与云端同步。",
            ["时间线瀑布流与相对时间展示", "#标签 高亮与一键筛选", "本地离线秒开与可见性权限控制"],
        ),
        _feature_card(
            "跨版本增量升级",
            "无论相隔多少个版本未升级，都能一次性查看从本机版本到最新版本的全量更新记录。",
            ["官方源与 GitHub 双通道冗余", "应用内自动检查更新与说明聚合", "弱网自动重试与完整性校验（SHA-256）"],
        ),
    ]
    out.append('<div style="display:grid;grid-template-columns:repeat(auto-fit,minmax(250px,1fr));gap:14px;margin:6px 0 24px">')
    out.extend(cards)
    out.append('</div>')
    out.append("")

    # 5) 版本更新历史
    out.append("## 版本更新历史")
    out.append("")
    for i, item in enumerate(history):
        v_name = _esc(item.get("versionName", ""))
        p_time = _esc(str(item.get("publishTime", "")).split(" ")[0])
        suffix = "（当前最新版）" if i == 0 else ""
        out.append(f"**v{v_name}{suffix}** · {p_time}")
        out.append("")
        for line in _clean_changelog_lines(item.get("changelog", "")):
            if "：" in line:
                title, desc = line.split("：", 1)
                out.append(f"- **{_esc(title)}**：{_esc(desc)}")
            else:
                out.append(f"- {_esc(line)}")
        out.append("")
    return "\n".join(out).strip() + "\n"


PORTAL_SERVICES = [
    {
        "title": "流口水的主博客",
        "badge": "VanBlog",
        "desc": "个人主博客与技术沉淀平台：全栈开发实战、系统运维、生活随笔与长文归档，支持全局搜索与深色模式。",
        "url": "https://example.com",
        "label": "进入主站",
    },
    {
        "title": "LiuKoushuiHub 客户端",
        "badge": "Android",
        "desc": "官方全栈 Android 客户端，集成博客阅读、Memos 日记、Vikunja 待办与 AI 助手。",
        "url": "https://example.com/download",
        "label": "查看与下载",
    },
    {
        "title": "Memos 便签与日记",
        "badge": "日记",
        "desc": "轻量私密的即时想法记录服务，支持 Markdown 渲染、多图网格、标签筛选与 REST API 同步。",
        "url": "https://memos.example.com",
        "label": "打开 Memos",
    },
    {
        "title": "Vikunja 待办",
        "badge": "待办",
        "desc": "个人任务与看板管理，支持项目分类、优先级、到期提醒与多端同步。",
        "url": "https://todo.example.com",
        "label": "打开 Vikunja",
    },
    {
        "title": "Uptime Kuma 状态监控",
        "badge": "运维",
        "desc": "服务可用性探活与告警，实时查看各站点在线状态。",
        "url": "https://kuma.example.com",
        "label": "打开监控",
    },
    {
        "title": "账号服务 hub-accounts",
        "badge": "账号",
        "desc": "多账号主服务：登录下发各服务 token、申请开通与凭据管理。",
        "url": "https://accounts.example.com",
        "label": "打开账号服务",
    },
]


def build_portal_markdown() -> str:
    data = load_version_manifest()
    version = str(data["versionName"]).strip()
    out: list[str] = []

    out.append('<div style="text-align:center;margin:6px 0 22px">')
    out.append('<p style="margin:0;font-size:28px;font-weight:700;line-height:1.3">矩阵服务导航</p>')
    out.append('<p style="margin:8px 0 0;color:#666">聚合个人主博客、移动客户端、日记、待办与运维服务的统一入口。</p>')
    out.append(f'<p style="margin:6px 0 0;color:#999;font-size:13px">当前客户端版本：v{_esc(version)}</p>')
    out.append('</div>')
    out.append("")

    out.append("## 服务入口")
    out.append("")
    cards = []
    for s_ in PORTAL_SERVICES:
        cards.append(
            '<div style="display:flex;flex-direction:column;height:100%;border:1px solid #e5e7eb;border-radius:14px;padding:16px;background:#fafbfc">'
            f'<p style="margin:0 0 4px;font-size:17px;font-weight:700">{s_["title"]}'
            f'<span style="margin-left:8px;padding:2px 8px;border-radius:999px;background:#eef2ff;color:#4f46e5;font-size:12px;font-weight:600">{s_["badge"]}</span></p>'
            f'<p style="flex:1;margin:8px 0 12px;font-size:14px;color:#57606a;line-height:1.6">{s_["desc"]}</p>'
            f'<a href="{s_["url"]}" style="align-self:flex-start;display:inline-flex;align-items:center;padding:8px 16px;border-radius:9px;'
            f'background:#2563eb;color:#ffffff;font-weight:600;font-size:14px;text-decoration:none">{s_["label"]}</a>'
            '</div>'
        )
    out.append('<div style="display:grid;grid-template-columns:repeat(auto-fit,minmax(250px,1fr));gap:14px;margin:6px 0 24px">')
    out.extend(cards)
    out.append('</div>')
    out.append("")

    out.append("## 基础设施")
    out.append("")
    out.append("| 组件 | 说明 |")
    out.append("| --- | --- |")
    out.append("| 服务器 | 203.0.113.10（GCP 台湾过渡机，e2-medium） |")
    out.append("| 反向代理 | OpenResty + HTTP/2 长连接（`hub-openresty`） |")
    out.append("| 容器编排 | Docker Compose（`/data/hub/`，已去 1Panel 化） |")
    out.append("| 传输安全 | TLS 1.3 + 限流防护 + Cloudflare 边缘 |")
    out.append("")
    return "\n".join(out).strip() + "\n"


if __name__ == "__main__":
    print(build_download_markdown()[:1200])
    print("...")
    print(build_portal_markdown()[:800])
