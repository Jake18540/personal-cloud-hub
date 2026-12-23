import os
import sys
from pathlib import Path

_SCRIPTS_DIR = Path(__file__).resolve().parent
if str(_SCRIPTS_DIR) not in sys.path:
    sys.path.insert(0, str(_SCRIPTS_DIR))

from halo_deploy_utils import load_version_manifest, probe_service_status  # noqa: E402


def get_latest_app_version():
    data = load_version_manifest()
    return f"v{str(data['versionName']).strip()}"


def build_portal_page_html(probe_fn=probe_service_status):
    app_version_label = get_latest_app_version()

    blog_status, blog_status_text = probe_fn("https://example.com")
    app_status, _ = probe_fn("https://example.com/download")
    memos_status, memos_status_text = probe_fn("https://memos.example.com")
    ops_status, ops_status_text = probe_fn(
        "https://203.0.113.10:14854",
        allow_protected_tls_error=True,
    )

    app_status_text = app_version_label if app_status == "online" else f"{app_version_label} · 异常"

    sites = [
        {
            "id": "blog",
            "category": "core",
            "category_name": "核心主站",
            "icon": '<svg width="22" height="22" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M4 19.5A2.5 2.5 0 0 1 6.5 17H20"></path><path d="M6.5 2H20v20H6.5A2.5 2.5 0 0 1 4 19.5v-15A2.5 2.5 0 0 1 6.5 2z"></path></svg>',
            "icon_bg": "#2563eb",
            "title": "流口水的主博客",
            "badge": "VanBlog 2",
            "status": blog_status,
            "status_text": blog_status_text,
            "desc": "基于 VanBlog 架构搭建的个人主博客与技术沉淀平台。涵盖全栈开发实战、系统运维、生活随笔与长文归档，支持全局极速搜索与深色模式沉浸式阅读。",
            "tags": ["VanBlog", "全栈技术", "生活随笔", "Markdown"],
            "primary_url": "https://example.com",
            "primary_label": "进入主站",
            "secondary_url": "http://203.0.113.10",
            "secondary_label": "IP 直连",
        },
        {
            "id": "app",
            "category": "mobile",
            "category_name": "移动应用",
            "icon": '<svg width="22" height="22" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><rect x="5" y="2" width="14" height="20" rx="2" ry="2"></rect><line x1="12" y1="18" x2="12.01" y2="18"></line></svg>',
            "icon_bg": "#16a34a",
            "title": "LiuKoushuiHub 客户端",
            "badge": "Android 原生",
            "status": app_status,
            "status_text": app_status_text,
            "desc": "官方专属全栈 Android 移动客户端。原生集成 VanBlog 博客即时阅读、Memos 灵感日记与随手便签、Vikunja 云端待办任务管理，随时随地高效创作与记录。",
            "tags": ["Android", "Material 3", "Compose", "日记/待办双同步"],
            "primary_url": "https://example.com/download",
            "primary_label": "客户端介绍",
            "secondary_url": "http://203.0.113.10/app/LiuKoushui.apk",
            "secondary_label": "APK 下载",
        },
        {
            "id": "memos",
            "category": "tools",
            "category_name": "效率工具",
            "icon": '<svg width="22" height="22" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M14 2H6a2 2 0 0 0-2 2v16a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V8z"></path><polyline points="14 2 14 8 20 8"></polyline><line x1="16" y1="13" x2="8" y2="13"></line><line x1="16" y1="17" x2="8" y2="17"></line><polyline points="10 9 9 9 8 9"></polyline></svg>',
            "icon_bg": "#7c3aed",
            "title": "Memos 便签与日记",
            "badge": "私密便签",
            "status": memos_status,
            "status_text": memos_status_text,
            "desc": "轻量私密、极简现代的即时想法与日常闪念记录服务。支持 Markdown 实时渲染、多图网格、标签快速筛选与 REST API 无缝同步至 Android App。",
            "tags": ["灵感速记", "碎片想法", "REST API", "私密便签"],
            "primary_url": "https://memos.example.com",
            "primary_label": "打开 Memos",
            "secondary_url": "",
            "secondary_label": "",
        },
        {
            "id": "ops",
            "category": "infra",
            "category_name": "系统运维",
            "icon": '<svg width="22" height="22" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><rect x="2" y="2" width="20" height="8" rx="2" ry="2"></rect><rect x="2" y="14" width="20" height="8" rx="2" ry="2"></rect><line x1="6" y1="6" x2="6.01" y2="6"></line><line x1="6" y1="18" x2="6.01" y2="18"></line></svg>',
            "icon_bg": "#334155",
            "title": "1Panel 运维控制台",
            "badge": "Linux 运维",
            "status": ops_status,
            "status_text": ops_status_text,
            "desc": "现代化开源 Linux 服务器运维与 Docker 容器综合控制台。实时监控服务器 CPU、内存、存储与网络流量，统一管控容器编排与反向代理健康状态。",
            "tags": ["运维监控", "Docker", "OpenResty", "需管理员凭据"],
            "primary_url": "https://203.0.113.10:14854",
            "primary_label": "运维管理入口",
            "secondary_url": "",
            "secondary_label": "",
        },
    ]

    cards_html = []
    for s in sites:
        tags_html = "".join([f'<span class="portal-tag">#{t}</span>' for t in s["tags"]])

        if s["status"] == "online":
            status_pulse_class = "portal-pulse-green"
        elif s["status"] == "degraded":
            status_pulse_class = "portal-pulse-red"
        else:
            status_pulse_class = "portal-pulse-amber"

        secondary_btn_html = ""
        if s["secondary_url"]:
            secondary_btn_html = f'''<a href="{s["secondary_url"]}" target="_blank" rel="noopener noreferrer" class="portal-btn portal-btn-sub">
              {s["secondary_label"]}
            </a>'''
            
        cards_html.append(f'''
      <div class="portal-card" data-category="{s["category"]}" data-id="{s["id"]}" data-keywords="{s["title"]} {s["badge"]} {" ".join(s["tags"])} {s["desc"]}">
        <div class="portal-card-header">
          <div class="portal-icon-box" style="background: {s["icon_bg"]};">
            <span class="portal-icon">{s["icon"]}</span>
          </div>
          <div class="portal-header-info">
            <div class="portal-title-row">
              <h3 class="portal-card-title">{s["title"]}</h3>
              <span class="portal-status-badge {status_pulse_class}">
                <span class="portal-pulse-dot"></span>
                {s["status_text"]}
              </span>
            </div>
            <span class="portal-category-chip">{s["badge"]}</span>
          </div>
        </div>

        <p class="portal-card-desc">{s["desc"]}</p>

        <div class="portal-tag-list">
          {tags_html}
        </div>

        <div class="portal-card-footer">
          <div class="portal-actions-left">
            <a href="{s["primary_url"]}" target="_blank" rel="noopener noreferrer" class="portal-btn portal-btn-main">
              <span>{s["primary_label"]}</span>
              <svg class="portal-arrow" viewBox="0 0 20 20" fill="currentColor">
                <path fill-rule="evenodd" d="M10.293 3.293a1 1 0 011.414 0l6 6a1 1 0 010 1.414l-6 6a1 1 0 01-1.414-1.414L14.586 11H3a1 1 0 110-2h11.586l-4.293-4.293a1 1 0 010-1.414z" clip-rule="evenodd"/>
              </svg>
            </a>
            {secondary_btn_html}
          </div>
          <button class="portal-btn-copy" onclick="copyPortalLink('{s["primary_url"]}', this)" title="复制访问链接">
            <svg class="portal-copy-icon" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
              <rect x="9" y="9" width="13" height="13" rx="2" ry="2"></rect>
              <path d="M5 15H4a2 2 0 0 1-2-2V4a2 2 0 0 1 2-2h9a2 2 0 0 1 2 2v1"></path>
            </svg>
            <span class="portal-copy-text">复制</span>
          </button>
        </div>
      </div>
''')

    category_order = [
        ("core", "核心主站"),
        ("mobile", "移动客户端"),
        ("tools", "效率工具"),
        ("study", "在线学习"),
        ("infra", "系统运维"),
    ]
    active_categories = {s["category"] for s in sites}
    tabs_html = [f'<button class="portal-tab active" data-filter="all" onclick="filterPortalCategory(\'all\', this)">全部服务 ({len(sites)})</button>']
    for cat_id, cat_name in category_order:
        if cat_id in active_categories:
            tabs_html.append(f'<button class="portal-tab" data-filter="{cat_id}" onclick="filterPortalCategory(\'{cat_id}\', this)">{cat_name}</button>')
    tabs_rendered = "\n        ".join(tabs_html)

    cards_rendered = "\n".join(cards_html)

    html = f'''<div class="portal-container">
  <!-- 顶部 Hero 展台 -->
  <div class="portal-hero">
    <div class="portal-hero-badge">
      <span class="portal-badge-dot"></span>
      <span>服务导航</span>
      <span class="portal-badge-count">{len(sites)} 个服务</span>
    </div>
    <h1 class="portal-hero-title">矩阵服务导航</h1>
    <p class="portal-hero-subtitle">聚合个人主博客、移动客户端、灵感日记与服务器运维管理。</p>

    <!-- 搜索与筛选工具栏 -->
    <div class="portal-toolbar">
      <div class="portal-search-box">
        <svg class="portal-search-icon" viewBox="0 0 20 20" fill="currentColor">
          <path fill-rule="evenodd" d="M8 4a4 4 0 100 8 4 4 0 000-8zM2 8a6 6 0 1110.89 3.476l4.817 4.817a1 1 0 01-1.414 1.414l-4.816-4.816A6 6 0 012 8z" clip-rule="evenodd"/>
        </svg>
        <input type="text" id="portalSearchInput" class="portal-search-input" placeholder="输入关键词实时过滤服务名称、技术栈或介绍..." oninput="handlePortalSearch()" />
        <button id="portalClearBtn" class="portal-clear-btn" onclick="clearPortalSearch()" style="display: none;">✕</button>
      </div>

      <div class="portal-filter-tabs">
        {tabs_rendered}
      </div>
    </div>
  </div>

  <!-- 服务卡片栅格网格 -->
  <div class="portal-grid" id="portalCardsGrid">
{cards_rendered}
  </div>

  <!-- 搜索无结果占位提示 -->
  <div id="portalNoResult" class="portal-no-result" style="display: none;">
    <div class="portal-no-result-icon">
      <svg width="40" height="40" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.5" stroke-linecap="round" stroke-linejoin="round"><circle cx="11" cy="11" r="8"></circle><line x1="21" y1="21" x2="16.65" y2="16.65"></line></svg>
    </div>
    <h3>未找到匹配的站点或服务</h3>
    <p>请尝试不同的关键词，或点击上方分类标签切换浏览。</p>
    <button class="portal-btn portal-btn-main" onclick="clearPortalSearch()">查看全部服务</button>
  </div>

  <!-- 服务器与基础设施概览底栏 -->
  <div class="portal-infra-section">
    <div class="portal-infra-header">
      <div class="portal-infra-title-box">
        <span class="portal-infra-badge">INFRASTRUCTURE</span>
        <h2 class="portal-infra-title">基础设施与系统架构</h2>
      </div>
      <div class="portal-infra-status">
        <span class="portal-pulse-dot" style="background:#10b981;"></span>
        <span>全链路监控运行中</span>
      </div>
    </div>

    <div class="portal-infra-grid">
      <div class="portal-infra-card">
        <div class="portal-infra-card-icon">
          <svg width="20" height="20" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><circle cx="12" cy="12" r="10"></circle><line x1="2" y1="12" x2="22" y2="12"></line><path d="M12 2a15.3 15.3 0 0 1 4 10 15.3 15.3 0 0 1-4 10 15.3 15.3 0 0 1-4-10 15.3 15.3 0 0 1 4-10z"></path></svg>
        </div>
        <div class="portal-infra-card-info">
          <span class="portal-infra-label">服务器固定 IP</span>
          <span class="portal-infra-val">203.0.113.10</span>
          <p class="portal-infra-sub">独立公网弹性 IP，防止域名波动</p>
        </div>
      </div>

      <div class="portal-infra-card">
        <div class="portal-infra-card-icon">
          <svg width="20" height="20" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><polygon points="13 2 3 14 12 14 11 22 21 10 12 10 13 2"></polygon></svg>
        </div>
        <div class="portal-infra-card-info">
          <span class="portal-infra-label">高性能反向代理</span>
          <span class="portal-infra-val">OpenResty 1.31 + HTTP/2</span>
          <p class="portal-infra-sub">长连接保活池，毫秒级响应分发</p>
        </div>
      </div>

      <div class="portal-infra-card">
        <div class="portal-infra-card-icon">
          <svg width="20" height="20" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><line x1="16.5" y1="9.4" x2="7.5" y2="4.21"></line><path d="M21 16V8a2 2 0 0 0-1-1.73l-7-4a2 2 0 0 0-2 0l-7 4A2 2 0 0 0 3 8v8a2 2 0 0 0 1 1.73l7 4a2 2 0 0 0 2 0l7-4A2 2 0 0 0 21 16z"></path><polyline points="3.27 6.96 12 12.01 20.73 6.96"></polyline><line x1="12" y1="22.08" x2="12" y2="12"></line></svg>
        </div>
        <div class="portal-infra-card-info">
          <span class="portal-infra-label">容器化编排</span>
          <span class="portal-infra-val">Docker + 1Panel</span>
          <p class="portal-infra-sub">服务沙箱隔离，支持异构灾备</p>
        </div>
      </div>

      <div class="portal-infra-card">
        <div class="portal-infra-card-icon">
          <svg width="20" height="20" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M12 22s8-4 8-10V5l-8-3-8 3v7c0 6 8 10 8 10z"></path></svg>
        </div>
        <div class="portal-infra-card-info">
          <span class="portal-infra-label">传输与安全加固</span>
          <span class="portal-infra-val">TLS 1.3 + 限流防护</span>
          <p class="portal-infra-sub">Cloudflare 边缘缓存与攻击拦截</p>
        </div>
      </div>
    </div>
  </div>

  <!-- 轻量全局通知 Toast -->
  <div id="portalToast" class="portal-toast">已复制链接到剪贴板！</div>
</div>

<style>
/* 根容器与主题变量自适应 */
.portal-container {{
  --p-primary: #2563eb;
  --p-primary-hover: #1d4ed8;
  --p-accent: #16a34a;
  --p-bg: var(--background, #fafafa);
  --p-card-bg: var(--card-bg, #ffffff);
  --p-card-border: var(--line-color, rgba(0, 0, 0, 0.08));
  --p-text-main: var(--deep-text, #171717);
  --p-text-sub: var(--btn-content, #525252);
  --p-text-muted: #737373;
  --p-tag-bg: var(--btn-regular-bg, #f4f4f5);
  --p-shadow: 0 1px 3px rgba(0, 0, 0, 0.04), 0 1px 2px rgba(0, 0, 0, 0.02);
  --p-shadow-hover: 0 4px 12px rgba(0, 0, 0, 0.06);
  font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, "Helvetica Neue", Arial, sans-serif;
  max-width: 1200px;
  margin: 0 auto;
  padding: 10px 16px 40px;
  box-sizing: border-box;
}}

/* 深色模式兼容 */
[data-theme='dark'] .portal-container,
.dark .portal-container {{
  --p-bg: #0f0f10;
  --p-card-bg: #141415;
  --p-card-border: rgba(255, 255, 255, 0.08);
  --p-text-main: #ededed;
  --p-text-sub: #a1a1a6;
  --p-text-muted: #85858b;
  --p-tag-bg: #19191b;
  --p-shadow: 0 1px 3px rgba(0, 0, 0, 0.3);
  --p-shadow-hover: 0 4px 14px rgba(0, 0, 0, 0.4);
}}

@media (prefers-color-scheme: dark) {{
  :root:not([data-theme='light']) .portal-container {{
    --p-bg: #0f0f10;
    --p-card-bg: #141415;
    --p-card-border: rgba(255, 255, 255, 0.08);
    --p-text-main: #ededed;
    --p-text-sub: #a1a1a6;
    --p-text-muted: #85858b;
    --p-tag-bg: #19191b;
    --p-shadow: 0 1px 3px rgba(0, 0, 0, 0.3);
    --p-shadow-hover: 0 4px 14px rgba(0, 0, 0, 0.4);
  }}
}}

/* 顶部 Hero 展台 */
.portal-hero {{
  text-align: center;
  padding: 32px 16px 24px;
  margin-bottom: 24px;
}}

.portal-hero-badge {{
  display: inline-flex;
  align-items: center;
  gap: 8px;
  padding: 4px 12px;
  background: var(--p-tag-bg);
  border: 1px solid var(--p-card-border);
  border-radius: 9999px;
  font-size: 0.8rem;
  font-weight: 500;
  color: var(--p-text-sub);
  margin-bottom: 16px;
}}

.portal-badge-dot {{
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: #16a34a;
}}

.portal-badge-count {{
  background: transparent;
  color: var(--p-text-muted);
  padding: 0;
  border-radius: 0;
  font-size: 0.75rem;
  font-weight: 500;
  font-variant-numeric: tabular-nums;
}}

.portal-hero-title {{
  font-size: 2rem;
  font-weight: 600;
  color: var(--p-text-main);
  margin: 0 0 10px 0;
  letter-spacing: -0.02em;
  line-height: 1.25;
}}

.portal-hero-subtitle {{
  font-size: 1.05rem;
  color: var(--p-text-sub);
  max-width: 680px;
  margin: 0 auto 28px;
  line-height: 1.6;
}}

/* 搜索与工具栏 */
.portal-toolbar {{
  max-width: 780px;
  margin: 0 auto;
  display: flex;
  flex-direction: column;
  gap: 16px;
}}

.portal-search-box {{
  position: relative;
  width: 100%;
}}

.portal-search-icon {{
  position: absolute;
  left: 16px;
  top: 50%;
  transform: translateY(-50%);
  width: 20px;
  height: 20px;
  color: var(--p-text-muted);
  pointer-events: none;
}}

.portal-search-input {{
  width: 100%;
  padding: 11px 40px 11px 40px;
  border-radius: 8px;
  border: 1px solid var(--p-card-border);
  background: var(--p-card-bg);
  color: var(--p-text-main);
  font-size: 0.92rem;
  box-shadow: none;
  transition: border-color 0.15s ease;
  box-sizing: border-box;
  outline: none;
}}

.portal-search-input:focus {{
  border-color: var(--p-primary);
  box-shadow: none;
}}

.portal-clear-btn {{
  position: absolute;
  right: 14px;
  top: 50%;
  transform: translateY(-50%);
  background: var(--p-tag-bg);
  border: none;
  width: 22px;
  height: 22px;
  border-radius: 50%;
  cursor: pointer;
  color: var(--p-text-muted);
  display: flex;
  align-items: center;
  justify-content: center;
  font-size: 11px;
}}

.portal-clear-btn:hover {{
  color: var(--p-text-main);
}}

/* 分类标签栏 */
.portal-filter-tabs {{
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  justify-content: center;
}}

.portal-tab {{
  padding: 6px 13px;
  border-radius: 8px;
  border: 1px solid var(--p-card-border);
  background: var(--p-card-bg);
  color: var(--p-text-sub);
  font-size: 0.84rem;
  font-weight: 500;
  cursor: pointer;
  transition: all 0.15s ease;
}}

.portal-tab:hover {{
  border-color: var(--p-text-muted);
  color: var(--p-text-main);
}}

.portal-tab.active {{
  background: var(--p-primary);
  border-color: var(--p-primary);
  color: #ffffff;
  box-shadow: none;
}}

/* 卡片栅格 */
.portal-grid {{
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(340px, 1fr));
  gap: 20px;
  margin-top: 20px;
}}

/* 单张卡片样式 */
.portal-card {{
  background: var(--p-card-bg);
  border: 1px solid var(--p-card-border);
  border-radius: 12px;
  padding: 20px;
  box-shadow: var(--p-shadow);
  display: flex;
  flex-direction: column;
  transition: border-color 0.15s ease, box-shadow 0.15s ease, transform 0.15s ease;
  box-sizing: border-box;
  position: relative;
  overflow: hidden;
}}

.portal-card:hover {{
  transform: translateY(-2px);
  box-shadow: var(--p-shadow-hover);
  border-color: var(--p-card-border);
}}

/* 卡片顶部 */
.portal-card-header {{
  display: flex;
  align-items: center;
  gap: 14px;
  margin-bottom: 14px;
}}

.portal-icon-box {{
  width: 40px;
  height: 40px;
  border-radius: 8px;
  display: flex;
  align-items: center;
  justify-content: center;
  box-shadow: none;
  flex-shrink: 0;
  color: #ffffff;
}}

.portal-icon {{
  display: flex;
  align-items: center;
  justify-content: center;
  line-height: 1;
}}

.portal-header-info {{
  flex: 1;
  min-width: 0;
}}

.portal-title-row {{
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  margin-bottom: 4px;
}}

.portal-card-title {{
  font-size: 1.05rem;
  font-weight: 600;
  color: var(--p-text-main);
  margin: 0;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}}

.portal-status-badge {{
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 2px 7px;
  border-radius: 4px;
  font-size: 0.72rem;
  font-weight: 500;
  font-variant-numeric: tabular-nums;
  flex-shrink: 0;
}}

.portal-pulse-green {{
  background: rgba(22, 163, 74, 0.08);
  color: #16a34a;
  border: 1px solid rgba(22, 163, 74, 0.2);
}}

.portal-pulse-amber {{
  background: rgba(217, 119, 6, 0.08);
  color: #d97706;
  border: 1px solid rgba(217, 119, 6, 0.2);
}}

.portal-pulse-red {{
  background: rgba(220, 38, 38, 0.08);
  color: #dc2626;
  border: 1px solid rgba(220, 38, 38, 0.25);
}}

.portal-pulse-dot {{
  width: 5px;
  height: 5px;
  border-radius: 50%;
  background: currentColor;
}}

.portal-category-chip {{
  font-size: 0.76rem;
  color: var(--p-text-muted);
  font-weight: 400;
}}

/* 卡片内容 */
.portal-card-desc {{
  font-size: 0.88rem;
  line-height: 1.55;
  color: var(--p-text-sub);
  margin: 0 0 16px 0;
  flex: 1;
}}

/* 标签列表 */
.portal-tag-list {{
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  margin-bottom: 18px;
}}

.portal-tag {{
  font-size: 0.75rem;
  color: var(--p-text-muted);
  background: var(--p-tag-bg);
  padding: 2px 7px;
  border-radius: 4px;
  font-weight: 400;
}}

/* 卡片底部操作 */
.portal-card-footer {{
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  padding-top: 14px;
  border-top: 1px solid var(--p-card-border);
}}

.portal-actions-left {{
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}}

.portal-btn {{
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 6px 12px;
  border-radius: 8px;
  font-size: 0.82rem;
  font-weight: 500;
  text-decoration: none !important;
  cursor: pointer;
  transition: background-color 0.15s ease, border-color 0.15s ease;
  box-sizing: border-box;
}}

.portal-btn-main {{
  background: var(--p-primary);
  color: #ffffff !important;
  box-shadow: none;
}}

.portal-btn-main:hover {{
  background: var(--p-primary-hover);
  box-shadow: none;
}}

.portal-arrow {{
  width: 14px;
  height: 14px;
  transition: transform 0.15s ease;
}}

.portal-btn-main:hover .portal-arrow {{
  transform: translateX(2px);
}}

.portal-btn-sub {{
  background: transparent;
  color: var(--p-text-sub) !important;
  border: 1px solid var(--p-card-border);
}}

.portal-btn-sub:hover {{
  border-color: var(--p-text-muted);
  color: var(--p-text-main) !important;
}}

.portal-btn-copy {{
  background: transparent;
  border: 1px solid var(--p-card-border);
  border-radius: 8px;
  color: var(--p-text-muted);
  cursor: pointer;
  padding: 5px 9px;
  font-size: 0.76rem;
  display: inline-flex;
  align-items: center;
  gap: 5px;
  transition: all 0.15s ease;
}}

.portal-btn-copy:hover {{
  color: var(--p-text-main);
  border-color: var(--p-text-muted);
}}

.portal-copy-icon {{
  width: 14px;
  height: 14px;
}}

/* 无结果提示 */
.portal-no-result {{
  text-align: center;
  padding: 60px 20px;
}}

.portal-no-result-icon {{
  font-size: 48px;
  margin-bottom: 12px;
}}

.portal-no-result h3 {{
  font-size: 1.2rem;
  color: var(--p-text-main);
  margin: 0 0 8px 0;
}}

.portal-no-result p {{
  font-size: 0.9rem;
  color: var(--p-text-sub);
  margin: 0 0 20px 0;
}}

/* 基础设施概览 */
.portal-infra-section {{
  margin-top: 40px;
  background: var(--p-card-bg);
  border: 1px solid var(--p-card-border);
  border-radius: 12px;
  padding: 24px;
  box-shadow: var(--p-shadow);
}}

.portal-infra-header {{
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 12px;
  margin-bottom: 20px;
  border-bottom: 1px solid var(--p-card-border);
  padding-bottom: 14px;
}}

.portal-infra-badge {{
  font-size: 0.72rem;
  font-weight: 500;
  letter-spacing: 0.04em;
  color: var(--p-text-muted);
  background: var(--p-tag-bg);
  border: 1px solid var(--p-card-border);
  padding: 2px 7px;
  border-radius: 4px;
}}

.portal-infra-title {{
  font-size: 1.15rem;
  font-weight: 600;
  color: var(--p-text-main);
  margin: 6px 0 0 0;
}}

.portal-infra-status {{
  display: inline-flex;
  align-items: center;
  gap: 7px;
  font-size: 0.8rem;
  font-weight: 500;
  color: var(--p-accent);
}}

.portal-infra-grid {{
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(240px, 1fr));
  gap: 14px;
}}

.portal-infra-card {{
  display: flex;
  align-items: flex-start;
  gap: 12px;
  padding: 14px;
  background: var(--p-tag-bg);
  border-radius: 8px;
}}

.portal-infra-card-icon {{
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 6px;
  background: var(--p-card-bg);
  border: 1px solid var(--p-card-border);
  border-radius: 6px;
  box-shadow: none;
  color: var(--p-text-main);
}}

.portal-infra-card-info {{
  display: flex;
  flex-direction: column;
  gap: 2px;
}}

.portal-infra-label {{
  font-size: 0.76rem;
  color: var(--p-text-muted);
  font-weight: 400;
}}

.portal-infra-val {{
  font-size: 0.94rem;
  font-weight: 600;
  color: var(--p-text-main);
  font-variant-numeric: tabular-nums;
}}

.portal-infra-sub {{
  font-size: 0.74rem;
  color: var(--p-text-sub);
  margin: 2px 0 0 0;
}}

/* 复制 Toast */
.portal-toast {{
  position: fixed;
  bottom: 24px;
  left: 50%;
  transform: translateX(-50%) translateY(100px);
  background: #18181b;
  color: #ffffff;
  padding: 8px 16px;
  border-radius: 8px;
  font-size: 0.84rem;
  font-weight: 500;
  box-shadow: 0 4px 12px rgba(0, 0, 0, 0.15);
  transition: transform 0.2s ease, opacity 0.2s ease;
  opacity: 0;
  pointer-events: none;
  z-index: 99999;
}}

.portal-toast.show {{
  transform: translateX(-50%) translateY(0);
  opacity: 1;
}}

/* 移动端适配 */
@media (max-width: 640px) {{
  .portal-hero-title {{
    font-size: 1.75rem;
  }}
  .portal-grid {{
    grid-template-columns: 1fr;
  }}
  .portal-card-footer {{
    flex-direction: column;
    align-items: stretch;
  }}
  .portal-actions-left {{
    width: 100%;
    justify-content: stretch;
  }}
  .portal-btn-main {{
    flex: 1;
    justify-content: center;
  }}
  .portal-btn-sub {{
    flex: 1;
    justify-content: center;
  }}
  .portal-btn-copy {{
    justify-content: center;
  }}
}}
</style>

<script>
// 实时搜索与分类筛选功能
let currentCategory = 'all';

function filterPortalCategory(cat, tabElement) {{
  currentCategory = cat;
  
  // 更新 Tab 激活状态
  document.querySelectorAll('.portal-tab').forEach(t => t.classList.remove('active'));
  if (tabElement) {{
    tabElement.classList.add('active');
  }}
  
  applyFilters();
}}

function handlePortalSearch() {{
  const query = document.getElementById('portalSearchInput').value.trim();
  const clearBtn = document.getElementById('portalClearBtn');
  clearBtn.style.display = query ? 'flex' : 'none';
  applyFilters();
}}

function clearPortalSearch() {{
  const input = document.getElementById('portalSearchInput');
  input.value = '';
  document.getElementById('portalClearBtn').style.display = 'none';
  currentCategory = 'all';
  document.querySelectorAll('.portal-tab').forEach(t => {{
    if (t.getAttribute('data-filter') === 'all') t.classList.add('active');
    else t.classList.remove('active');
  }});
  applyFilters();
}}

function applyFilters() {{
  const query = (document.getElementById('portalSearchInput').value || '').trim().toLowerCase();
  const cards = document.querySelectorAll('.portal-card');
  let visibleCount = 0;

  cards.forEach(card => {{
    const category = card.getAttribute('data-category');
    const keywords = (card.getAttribute('data-keywords') || '').toLowerCase();

    const matchesCategory = (currentCategory === 'all' || category === currentCategory);
    const matchesSearch = !query || keywords.includes(query);

    if (matchesCategory && matchesSearch) {{
      card.style.display = 'flex';
      visibleCount++;
    }} else {{
      card.style.display = 'none';
    }}
  }});

  const noResultEl = document.getElementById('portalNoResult');
  const gridEl = document.getElementById('portalCardsGrid');
  if (visibleCount === 0) {{
    noResultEl.style.display = 'block';
    gridEl.style.display = 'none';
  }} else {{
    noResultEl.style.display = 'none';
    gridEl.style.display = 'grid';
  }}
}}

// 复制链接功能（严格校验剪贴板写入真实结果，失败不误报「已复制!」）
function markCopySucceeded(url, btnElement) {{
  showToast('已成功复制链接: ' + url);
  if (btnElement) {{
    const textSpan = btnElement.querySelector('.portal-copy-text');
    if (textSpan) {{
      if (!textSpan.dataset.origText) {{
        textSpan.dataset.origText = textSpan.innerText;
      }}
      textSpan.innerText = '已复制!';
      clearTimeout(btnElement._copyResetTimer);
      btnElement._copyResetTimer = setTimeout(() => {{
        textSpan.innerText = textSpan.dataset.origText;
      }}, 1500);
    }}
  }}
}}

function markCopyFailed(url, btnElement) {{
  showToast('复制失败，请长按链接手动复制: ' + url);
  if (btnElement) {{
    const textSpan = btnElement.querySelector('.portal-copy-text');
    if (textSpan && textSpan.dataset.origText) {{
      textSpan.innerText = textSpan.dataset.origText;
    }}
  }}
}}

function fallbackExecCopy(url, btnElement) {{
  let ok = false;
  const textArea = document.createElement('textarea');
  textArea.value = url;
  textArea.setAttribute('readonly', '');
  textArea.style.position = 'fixed';
  textArea.style.opacity = '0';
  document.body.appendChild(textArea);
  try {{
    textArea.focus();
    textArea.select();
    ok = !!document.execCommand('copy');
  }} catch (e) {{
    ok = false;
  }} finally {{
    document.body.removeChild(textArea);
  }}
  if (ok) {{
    markCopySucceeded(url, btnElement);
  }} else {{
    markCopyFailed(url, btnElement);
  }}
}}

function copyPortalLink(url, btnElement) {{
  if (navigator.clipboard && navigator.clipboard.writeText) {{
    navigator.clipboard.writeText(url)
      .then(() => markCopySucceeded(url, btnElement))
      .catch(() => fallbackExecCopy(url, btnElement));
  }} else {{
    fallbackExecCopy(url, btnElement);
  }}
}}

function showToast(msg) {{
  const toast = document.getElementById('portalToast');
  if (!toast) return;
  toast.innerText = msg;
  toast.classList.add('show');
  setTimeout(() => {{
    toast.classList.remove('show');
  }}, 2200);
}}
</script>'''

    return html

if __name__ == "__main__":
    html = build_portal_page_html()
    print(f"✅ 生成 Portal 页面 HTML 成功，字符数: {len(html)}")
