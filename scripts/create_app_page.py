import html
import os
import sys
from pathlib import Path

_SCRIPTS_DIR = Path(__file__).resolve().parent
if str(_SCRIPTS_DIR) not in sys.path:
    sys.path.insert(0, str(_SCRIPTS_DIR))

from halo_deploy_utils import load_version_manifest  # noqa: E402


def build_app_page_html():
    data = load_version_manifest()

    latest_version_raw = str(data["versionName"]).strip()
    latest_version = html.escape(latest_version_raw, quote=True)
    latest_code = int(data["versionCode"])
    file_size_bytes = int(data["fileSize"])
    file_size_mb = f"{round(file_size_bytes / (1024 * 1024), 1)} MB"
    apk_name = html.escape(f"LiuKoushui-{latest_version_raw}.apk", quote=True)
    history = data.get("history", [])

    # 生成时间线 HTML（对所有外源文案执行 html.escape 防止 < > & 破坏 DOM 结构）
    timeline_items_html = []
    for i, item in enumerate(history):
        v_name = html.escape(str(item.get("versionName", "")), quote=True)
        p_time = html.escape(str(item.get("publishTime", "")).split(" ")[0], quote=True)
        raw_changelog = str(item.get("changelog", "") or "")
        normalized_changelog = raw_changelog.replace("\\r\\n", "\n").replace("\\n", "\n")
        log_lines = [l.strip() for l in normalized_changelog.splitlines() if l.strip()]

        is_latest = (i == 0)
        item_class = "hub-timeline-item hub-timeline-latest" if is_latest else "hub-timeline-item"
        badge_html = '<span class="hub-timeline-badge">当前最新版</span>' if is_latest else ''

        logs_li = []
        for line in log_lines:
            # 去除开头的 1. 2. 等标号，提取首个冒号做加粗
            clean_line = line
            if len(clean_line) > 2 and clean_line[0].isdigit() and clean_line[1] in [".", "、", " "]:
                clean_line = clean_line[2:].strip()
            elif len(clean_line) > 3 and clean_line[0:2].isdigit() and clean_line[2] in [".", "、", " "]:
                clean_line = clean_line[3:].strip()

            if "：" in clean_line:
                title, desc = clean_line.split("：", 1)
                logs_li.append(
                    f"<li><strong>{html.escape(title, quote=True)}</strong>：{html.escape(desc, quote=True)}</li>"
                )
            elif ":" in clean_line:
                title, desc = clean_line.split(":", 1)
                logs_li.append(
                    f"<li><strong>{html.escape(title, quote=True)}</strong>：{html.escape(desc, quote=True)}</li>"
                )
            else:
                logs_li.append(f"<li>{html.escape(clean_line, quote=True)}</li>")

        rendered_logs = "\n          ".join(logs_li)
        timeline_items_html.append(f"""    <div class="{item_class}">
      <div class="hub-timeline-dot"></div>
      <div class="hub-timeline-content">
        <div class="hub-timeline-header">
          <span class="hub-timeline-version">v{v_name}</span>
          {badge_html}
          <span class="hub-timeline-date">{p_time}</span>
        </div>
        <ul class="hub-timeline-logs">
          {rendered_logs}
        </ul>
      </div>
    </div>""")

    timeline_html = "\n\n".join(timeline_items_html)

    page_html = f"""<div class="hub-page-container">
  <!-- 顶部 Hero 展台 -->
  <div class="hub-hero-card">
    <div class="hub-hero-header">
      <div class="hub-logo-box">
        <img src="/app/logo.png" alt="LiuKoushuiHub Logo" class="hub-app-logo" />
      </div>
      <div class="hub-hero-info">
        <div class="hub-title-row">
          <h1 class="hub-app-title">LiuKoushuiHub</h1>
          <span class="hub-badge-version">v{latest_version} 最新版</span>
        </div>
        <p class="hub-app-slogan">专为个人独立博客与云原生服务量身打造的 Android 全栈移动客户端</p>
        <div class="hub-tag-cloud">
          <span class="hub-tag">📱 Android 8.0+</span>
          <span class="hub-tag">📦 {file_size_mb}</span>
          <span class="hub-tag">⚡ 极速保活秒开</span>
          <span class="hub-tag">🛡️ 纯净开源无广告</span>
        </div>
      </div>
    </div>

    <!-- 操作按钮与二维码区域 -->
    <div class="hub-action-grid">
      <div class="hub-download-actions">
        <a href="/app/{apk_name}" class="hub-btn hub-btn-primary" download>
          <svg class="hub-icon" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round">
            <path d="M21 15v4a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2v-4"></path>
            <polyline points="7 10 12 15 17 10"></polyline>
            <line x1="12" y1="15" x2="12" y2="3"></line>
          </svg>
          <div class="hub-btn-text">
            <span class="hub-btn-main">立即下载安装包</span>
            <span class="hub-btn-sub">v{latest_version} 官方极速直链 ({file_size_mb})</span>
          </div>
        </a>

        <div class="hub-btn-group">
          <a href="/app/LiuKoushui.apk" class="hub-btn hub-btn-secondary" title="始终指向最新版本">
            <svg class="hub-icon" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
              <path d="M10 13a5 5 0 0 0 7.54.54l3-3a5 5 0 0 0-7.07-7.07l-1.72 1.71"></path>
              <path d="M14 11a5 5 0 0 0-7.54-.54l-3 3a5 5 0 0 0 7.07 7.07l1.71-1.71"></path>
            </svg>
            最新通用直链
          </a>

          <a href="https://github.com/your-org/LiuKoushuiHub" target="_blank" rel="noopener noreferrer" class="hub-btn hub-btn-outline">
            <svg class="hub-icon" viewBox="0 0 24 24" fill="currentColor">
              <path fill-rule="evenodd" clip-rule="evenodd" d="M12 2C6.477 2 2 6.484 2 12.017c0 4.425 2.865 8.18 6.839 9.504.5.092.682-.217.682-.483 0-.237-.008-.868-.013-1.703-2.782.605-3.369-1.343-3.369-1.343-.454-1.158-1.11-1.466-1.11-1.466-.908-.62.069-.608.069-.608 1.003.07 1.53 1.032 1.53 1.032.892 1.53 2.341 1.088 2.91.832.092-.647.35-1.088.636-1.338-2.22-.253-4.555-1.113-4.555-4.951 0-1.093.39-1.988 1.029-2.688-.103-.253-.446-1.272.098-2.65 0 0 .84-.27 2.75 1.026A9.564 9.564 0 0112 6.844c.85.004 1.705.115 2.504.337 1.909-1.296 2.747-1.027 2.747-1.027.546 1.379.202 2.398.1 2.651.64.7 1.028 1.595 1.028 2.688 0 3.848-2.339 4.695-4.566 4.943.359.309.678.92.678 1.855 0 1.338-.012 2.419-.012 2.747 0 .268.18.58.688.482A10.019 10.019 0 0022 12.017C22 6.484 17.522 2 12 2z"></path>
            </svg>
            GitHub 开源
          </a>
        </div>
      </div>

      <!-- 扫码下载卡片 -->
      <div class="hub-qr-card">
        <div class="hub-qr-wrapper">
          <img src="/app/qrcode.png" alt="扫码下载 APK" class="hub-qr-img" />
          <div class="hub-qr-overlay">
            <span class="hub-qr-tip">手机扫码极速安装</span>
          </div>
        </div>
        <p class="hub-qr-subtext">支持微信/相机/浏览器扫码</p>
      </div>
    </div>
  </div>

  <!-- 核心亮点卡片三列 -->
  <div class="hub-section-title">
    <span class="hub-section-indicator"></span>
    <h3>核心功能与亮点</h3>
  </div>

  <div class="hub-features-grid">
    <div class="hub-feature-card">
      <div class="hub-feature-icon-box hub-icon-halo">
        <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
          <path d="M12 2L2 7l10 5 10-5-10-5zM2 17l10 5 10-5M2 12l10 5 10-5"></path>
        </svg>
      </div>
      <h4>VanBlog 博客文章阅读</h4>
      <p>基于持久连接池保活与本地缓存，后台切回秒级呈现博文。内置作者专属管理后台通道，随时发文管理。</p>
      <ul class="hub-feature-list">
        <li>全站强缓存与硬件加速渲染</li>
        <li>移动端随时发布与编辑文章</li>
        <li>深浅色主题自适应与沉浸式阅读</li>
      </ul>
    </div>

    <div class="hub-feature-card">
      <div class="hub-feature-icon-box hub-icon-todo">
        <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
          <path d="M9 11l3 3L22 4"></path>
          <path d="M21 12v7a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2h11"></path>
        </svg>
      </div>
      <h4>Vikunja 待办任务</h4>
      <p>深度集成个人任务与敏捷看板管理系统，实时双向同步。随手记录灵感与日程，任务自动同步多端流转。</p>
      <ul class="hub-feature-list">
        <li>支持看板视图与多项目分类</li>
        <li>到期提醒预警与优先级排序</li>
        <li>离线数据保护与本地即时响应</li>
      </ul>
    </div>

    <div class="hub-feature-card">
      <div class="hub-feature-icon-box hub-icon-memos">
        <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
          <path d="M14 2H6a2 2 0 0 0-2 2v16a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V8z"></path>
          <polyline points="14 2 14 8 20 8"></polyline>
          <line x1="16" y1="13" x2="8" y2="13"></line>
          <line x1="16" y1="17" x2="8" y2="17"></line>
          <polyline points="10 9 9 9 8 9"></polyline>
        </svg>
      </div>
      <h4>Memos 随手日记</h4>
      <p>原生瀑布流时间线与 #标签 智能解析。底部弹出式极速速记，碎片想法随想随发，支持 Room 本地离线持久化与云端双向实时同步。</p>
      <ul class="hub-feature-list">
        <li>时间线瀑布流与相对时间展示</li>
        <li>#标签 语法高亮与一键筛选分类</li>
        <li>本地离线秒开与可见性权限控制</li>
      </ul>
    </div>

    <div class="hub-feature-card">
      <div class="hub-feature-icon-box hub-icon-update">
        <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
          <polyline points="23 4 23 10 17 10"></polyline>
          <polyline points="1 20 1 14 7 14"></polyline>
          <path d="M3.51 9a9 9 0 0 1 14.85-3.36L23 10M1 14l4.64 4.36A9 9 0 0 0 20.49 15"></path>
        </svg>
      </div>
      <h4>跨版本增量升级</h4>
      <p>支持跨版本更新说明聚合展示：无论用户相隔多少个版本未升级，均可一次性清晰查看从本机版本到最新版本的全量累计更新记录。</p>
      <ul class="hub-feature-list">
        <li>官方源与 GitHub 双通道冗余备用</li>
        <li>应用内自动检查更新与说明聚合</li>
        <li>弱网自动断线重试与完整性校验</li>
      </ul>
    </div>
  </div>

  <!-- 技术参数与架构 -->
  <div class="hub-section-title">
    <span class="hub-section-indicator"></span>
    <h3>技术规格与运行环境</h3>
  </div>

  <div class="hub-specs-card">
    <div class="hub-specs-grid">
      <div class="hub-spec-item">
        <span class="hub-spec-label">应用包名</span>
        <span class="hub-spec-value">online.liukoushuiblog.hub</span>
      </div>
      <div class="hub-spec-item">
        <span class="hub-spec-label">当前版本</span>
        <span class="hub-spec-value">v{latest_version} (Build {latest_code})</span>
      </div>
      <div class="hub-spec-item">
        <span class="hub-spec-label">安装包大小</span>
        <span class="hub-spec-value">{file_size_mb} ({file_size_bytes:,} 字节)</span>
      </div>
      <div class="hub-spec-item">
        <span class="hub-spec-label">最低系统需求</span>
        <span class="hub-spec-value">Android 8.0 (API 26) 及更高版本</span>
      </div>
      <div class="hub-spec-item">
        <span class="hub-spec-label">开发技术栈</span>
        <span class="hub-spec-value">Kotlin 2.0 · Jetpack · Material Design 3</span>
      </div>
      <div class="hub-spec-item">
        <span class="hub-spec-label">网络通信</span>
        <span class="hub-spec-value">OkHttp 4.12 智能连接池 · HTTP/2 Keep-Alive</span>
      </div>
      <div class="hub-spec-item">
        <span class="hub-spec-label">隐私与安全</span>
        <span class="hub-spec-value">仅申请标准网络与存储权限 · 零广告追踪</span>
      </div>
      <div class="hub-spec-item">
        <span class="hub-spec-label">开源协议</span>
        <span class="hub-spec-value">MIT License · your-org/LiuKoushuiHub</span>
      </div>
    </div>
  </div>

  <!-- 版本更新历史 -->
  <div class="hub-section-title">
    <span class="hub-section-indicator"></span>
    <h3>版本更新历史 (Changelog)</h3>
  </div>

  <div class="hub-timeline">
{timeline_html}
  </div>

  <!-- 安装说明与使用建议 -->
  <div class="hub-section-title">
    <span class="hub-section-indicator"></span>
    <h3>安装指南与后台配置建议</h3>
  </div>

  <div class="hub-faq-grid">
    <div class="hub-faq-card">
      <div class="hub-faq-q">
        <span class="hub-faq-icon">1</span>
        <h4>如何获得无延迟的后台唤醒与强提醒？</h4>
      </div>
      <div class="hub-faq-a">
        <p>系统针对后台应用有较为严格的省电冻结策略。建议在安装完成后进行一次配置：</p>
        <p><strong>长按桌面软件图标</strong> → <strong>应用信息</strong> → <strong>电池 / 省电策略</strong> → 勾选 <strong>无限制</strong>。设置后应用在后台切回时无需重建网络连接池，且保障到期提醒准时唤醒。</p>
      </div>
    </div>

    <div class="hub-faq-card">
      <div class="hub-faq-q">
        <span class="hub-faq-icon">2</span>
        <h4>安装时提示“未知来源应用”或纯净模式安全扫描？</h4>
      </div>
      <div class="hub-faq-a">
        <p>本项目为完全开源的个人工作站软件，未上架商业化应用商店。</p>
        <p>若系统提示未知来源，点击“允许来自此来源的应用安装”即可。华为、小米、OPPO、vivo 等机型若弹出纯净模式或风险检测，点击“继续安装”或“解除风险管控”即可放心使用。</p>
      </div>
    </div>

    <div class="hub-faq-card">
      <div class="hub-faq-q">
        <span class="hub-faq-icon">3</span>
        <h4>未来如何接收新版本推送？</h4>
      </div>
      <div class="hub-faq-a">
        <p>客户端已内置自动化版本检查与更新服务。只需在 App 内点击底部的 <strong>设置</strong> → <strong>检查更新</strong>，系统即会自动比对当前版本并拉取更新说明与安装包，点击即可一键升级。</p>
      </div>
    </div>
  </div>
</div>

<style>
/* 样式重置与命名空间 */
.hub-page-container {{
  max-width: 920px;
  margin: 10px auto 40px;
  font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, "Helvetica Neue", Arial, sans-serif;
  color: var(--deep-text, #2c3e50);
}}

/* 顶部 Hero 展台 */
.hub-hero-card {{
  background: var(--card-bg, rgba(255, 255, 255, 0.85));
  backdrop-filter: blur(16px);
  -webkit-backdrop-filter: blur(16px);
  border: 1px solid var(--line-color, rgba(0, 0, 0, 0.08));
  border-radius: 20px;
  padding: 32px;
  box-shadow: 0 10px 30px -10px rgba(0, 0, 0, 0.06);
  margin-bottom: 32px;
  transition: all 0.3s ease;
}}

.hub-hero-header {{
  display: flex;
  align-items: center;
  gap: 24px;
  margin-bottom: 28px;
}}

.hub-logo-box {{
  flex-shrink: 0;
  width: 96px;
  height: 96px;
  border-radius: 20px;
  padding: 4px;
  background: var(--btn-regular-bg, #f3f4f6);
  border: 1px solid var(--line-color, rgba(0, 0, 0, 0.08));
  display: flex;
  align-items: center;
  justify-content: center;
}}

.hub-app-logo {{
  width: 100%;
  height: 100%;
  border-radius: 16px;
  object-fit: cover;
  display: block;
}}

.hub-hero-info {{
  flex: 1;
  min-width: 0;
}}

.hub-title-row {{
  display: flex;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
  margin-bottom: 8px;
}}

.hub-app-title {{
  font-size: 2rem;
  font-weight: 600;
  margin: 0;
  color: var(--deep-text, #111827);
  letter-spacing: -0.02em;
}}

.hub-badge-version {{
  display: inline-block;
  padding: 3px 8px;
  background: #16a34a;
  color: #ffffff;
  border-radius: 6px;
  font-size: 0.8rem;
  font-weight: 500;
  letter-spacing: 0.02em;
}}

.hub-app-slogan {{
  font-size: 1.05rem;
  color: var(--btn-content, #4b5563);
  margin: 0 0 12px 0;
  line-height: 1.5;
}}

.hub-tag-cloud {{
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}}

.hub-tag {{
  background: var(--btn-regular-bg, #f3f4f6);
  color: var(--deep-text, #374151);
  padding: 4px 12px;
  border-radius: 6px;
  font-size: 0.82rem;
  font-weight: 500;
}}

/* 操作按钮与二维码区域 */
.hub-action-grid {{
  display: grid;
  grid-template-columns: 1fr auto;
  gap: 24px;
  align-items: center;
  padding-top: 20px;
  border-top: 1px dashed var(--line-color, rgba(0, 0, 0, 0.08));
}}

.hub-download-actions {{
  display: flex;
  flex-direction: column;
  gap: 12px;
}}

.hub-btn {{
  display: inline-flex;
  align-items: center;
  gap: 12px;
  padding: 12px 20px;
  border-radius: 10px;
  text-decoration: none;
  font-weight: 500;
  transition: background-color 0.15s ease, border-color 0.15s ease;
  box-sizing: border-box;
}}

.hub-btn-primary {{
  background: #2563eb;
  color: #ffffff !important;
  box-shadow: 0 1px 3px rgba(0, 0, 0, 0.08);
}}

.hub-btn-primary:hover {{
  background: #1d4ed8;
}}

.hub-btn-text {{
  display: flex;
  flex-direction: column;
  text-align: left;
}}

.hub-btn-main {{
  font-size: 1.05rem;
  font-weight: 700;
  line-height: 1.2;
}}

.hub-btn-sub {{
  font-size: 0.78rem;
  opacity: 0.88;
  font-weight: 400;
  margin-top: 2px;
}}

.hub-btn-group {{
  display: flex;
  gap: 10px;
  flex-wrap: wrap;
}}

.hub-btn-secondary {{
  background: var(--btn-regular-bg, #f3f4f6);
  color: var(--deep-text, #1f2937) !important;
  font-size: 0.88rem;
  padding: 9px 16px;
  border: 1px solid var(--line-color, rgba(0, 0, 0, 0.06));
}}

.hub-btn-secondary:hover {{
  background: var(--btn-regular-bg-hover, #e5e7eb);
  transform: translateY(-1px);
}}

.hub-btn-outline {{
  background: transparent;
  color: var(--deep-text, #374151) !important;
  border: 1px solid var(--line-color, rgba(0, 0, 0, 0.15));
  font-size: 0.88rem;
  padding: 9px 16px;
}}

.hub-btn-outline:hover {{
  border-color: #3b82f6;
  color: #3b82f6 !important;
  transform: translateY(-1px);
}}

.hub-icon {{
  width: 20px;
  height: 20px;
  flex-shrink: 0;
}}

/* 扫码卡片 */
.hub-qr-card {{
  text-align: center;
  background: var(--card-bg, #ffffff);
  border: 1px solid var(--line-color, rgba(0, 0, 0, 0.08));
  border-radius: 16px;
  padding: 14px 18px;
  box-shadow: 0 4px 16px rgba(0, 0, 0, 0.04);
}}

.hub-qr-wrapper {{
  position: relative;
  width: 130px;
  height: 130px;
  margin: 0 auto 8px;
  background: #ffffff;
  border-radius: 10px;
  padding: 6px;
  box-sizing: border-box;
  box-shadow: 0 2px 8px rgba(0,0,0,0.06);
}}

.hub-qr-img {{
  width: 100%;
  height: 100%;
  object-fit: contain;
  display: block;
}}

.hub-qr-overlay {{
  display: none;
}}

.hub-qr-subtext {{
  font-size: 0.76rem;
  color: var(--btn-content, #6b7280);
  margin: 0;
  font-weight: 500;
}}

/* 分节标题 */
.hub-section-title {{
  display: flex;
  align-items: center;
  gap: 10px;
  margin: 36px 0 18px 4px;
}}

.hub-section-indicator {{
  width: 4px;
  height: 20px;
  background: var(--primary, #3b82f6);
  border-radius: 4px;
}}

.hub-section-title h3 {{
  font-size: 1.35rem;
  font-weight: 700;
  margin: 0;
  color: var(--deep-text, #111827);
}}

/* 核心特性卡片 */
.hub-features-grid {{
  display: grid;
  grid-template-columns: repeat(2, 1fr);
  gap: 18px;
  margin-bottom: 32px;
}}

.hub-feature-card {{
  background: var(--card-bg, rgba(255, 255, 255, 0.85));
  border: 1px solid var(--line-color, rgba(0, 0, 0, 0.07));
  border-radius: 16px;
  padding: 22px 20px;
  transition: all 0.25s ease;
  display: flex;
  flex-direction: column;
}}

.hub-feature-card:hover {{
  transform: translateY(-3px);
  box-shadow: 0 12px 24px -6px rgba(0, 0, 0, 0.07);
  border-color: rgba(59, 130, 246, 0.3);
}}

.hub-feature-icon-box {{
  width: 44px;
  height: 44px;
  border-radius: 12px;
  display: flex;
  align-items: center;
  justify-content: center;
  margin-bottom: 16px;
}}

.hub-feature-icon-box svg {{
  width: 24px;
  height: 24px;
}}

.hub-icon-halo {{
  background: rgba(59, 130, 246, 0.12);
  color: #3b82f6;
}}

.hub-icon-todo {{
  background: rgba(16, 185, 129, 0.12);
  color: #10b981;
}}

.hub-icon-memos {{
  background: rgba(168, 85, 247, 0.12);
  color: #a855f7;
}}

.hub-icon-update {{
  background: rgba(245, 158, 11, 0.12);
  color: #f59e0b;
}}

.hub-feature-card h4 {{
  font-size: 1.15rem;
  font-weight: 700;
  margin: 0 0 10px 0;
  color: var(--deep-text, #111827);
}}

.hub-feature-card p {{
  font-size: 0.9rem;
  line-height: 1.6;
  color: var(--btn-content, #4b5563);
  margin: 0 0 14px 0;
  flex: 1;
}}

.hub-feature-list {{
  list-style: none;
  padding: 0;
  margin: 0;
  font-size: 0.82rem;
  color: var(--deep-text, #374151);
  display: flex;
  flex-direction: column;
  gap: 6px;
  border-top: 1px solid var(--line-color, rgba(0, 0, 0, 0.05));
  padding-top: 12px;
}}

/* 技术参数卡片 */
.hub-specs-card {{
  background: var(--card-bg, rgba(255, 255, 255, 0.85));
  border: 1px solid var(--line-color, rgba(0, 0, 0, 0.07));
  border-radius: 16px;
  padding: 24px;
  margin-bottom: 32px;
}}

.hub-specs-grid {{
  display: grid;
  grid-template-columns: repeat(2, 1fr);
  gap: 16px 24px;
}}

.hub-spec-item {{
  display: flex;
  flex-direction: column;
  gap: 4px;
  padding-bottom: 12px;
  border-bottom: 1px solid var(--line-color, rgba(0, 0, 0, 0.05));
}}

.hub-spec-label {{
  font-size: 0.8rem;
  color: var(--btn-content, #6b7280);
  font-weight: 500;
  text-transform: uppercase;
  letter-spacing: 0.04em;
}}

.hub-spec-value {{
  font-size: 0.95rem;
  color: var(--deep-text, #1f2937);
  font-weight: 600;
}}

/* 时间轴更新日志 */
.hub-timeline {{
  position: relative;
  padding-left: 24px;
  margin-bottom: 36px;
}}

.hub-timeline::before {{
  content: "";
  position: absolute;
  left: 7px;
  top: 10px;
  bottom: 10px;
  width: 2px;
  background: var(--line-color, rgba(0, 0, 0, 0.1));
}}

.hub-timeline-item {{
  position: relative;
  margin-bottom: 24px;
}}

.hub-timeline-dot {{
  position: absolute;
  left: -24px;
  top: 6px;
  width: 14px;
  height: 14px;
  border-radius: 50%;
  background: var(--btn-content, #9ca3af);
  border: 3px solid var(--card-bg, #ffffff);
  box-shadow: 0 0 0 2px rgba(0,0,0,0.05);
  transition: all 0.2s ease;
}}

.hub-timeline-latest .hub-timeline-dot {{
  background: #3b82f6;
  border-color: #ffffff;
  box-shadow: 0 0 0 3px rgba(59, 130, 246, 0.35);
}}

.hub-timeline-content {{
  background: var(--card-bg, rgba(255, 255, 255, 0.8));
  border: 1px solid var(--line-color, rgba(0, 0, 0, 0.07));
  border-radius: 14px;
  padding: 16px 20px;
  transition: all 0.2s ease;
}}

.hub-timeline-latest .hub-timeline-content {{
  border-color: rgba(59, 130, 246, 0.4);
  background: var(--card-bg, rgba(255, 255, 255, 0.95));
  box-shadow: 0 6px 20px -4px rgba(59, 130, 246, 0.08);
}}

.hub-timeline-header {{
  display: flex;
  align-items: center;
  gap: 10px;
  margin-bottom: 10px;
  flex-wrap: wrap;
}}

.hub-timeline-version {{
  font-size: 1.1rem;
  font-weight: 700;
  color: var(--deep-text, #111827);
}}

.hub-timeline-badge {{
  background: #3b82f6;
  color: #ffffff;
  font-size: 0.72rem;
  font-weight: 600;
  padding: 2px 8px;
  border-radius: 6px;
}}

.hub-timeline-date {{
  font-size: 0.8rem;
  color: var(--btn-content, #6b7280);
}}

.hub-timeline-logs {{
  list-style: disc;
  padding-left: 20px;
  margin: 0;
  font-size: 0.88rem;
  line-height: 1.6;
  color: var(--deep-text, #374151);
}}

.hub-timeline-logs li {{
  margin-bottom: 6px;
}}

.hub-timeline-logs li:last-child {{
  margin-bottom: 0;
}}

/* FAQ 卡片 */
.hub-faq-grid {{
  display: grid;
  grid-template-columns: 1fr;
  gap: 16px;
}}

.hub-faq-card {{
  background: var(--card-bg, rgba(255, 255, 255, 0.85));
  border: 1px solid var(--line-color, rgba(0, 0, 0, 0.07));
  border-radius: 14px;
  padding: 20px;
}}

.hub-faq-q {{
  display: flex;
  align-items: center;
  gap: 10px;
  margin-bottom: 10px;
}}

.hub-faq-icon {{
  font-size: 1.25rem;
}}

.hub-faq-q h4 {{
  font-size: 1.05rem;
  font-weight: 700;
  margin: 0;
  color: var(--deep-text, #111827);
}}

.hub-faq-a {{
  font-size: 0.9rem;
  line-height: 1.6;
  color: var(--btn-content, #4b5563);
  padding-left: 32px;
}}

.hub-faq-a p {{
  margin: 0 0 6px 0;
}}

.hub-faq-a p:last-child {{
  margin: 0;
}}

/* 移动端响应式适配 */
@media (max-width: 768px) {{
  .hub-hero-header {{
    flex-direction: column;
    text-align: center;
    gap: 16px;
  }}
  .hub-title-row {{
    justify-content: center;
  }}
  .hub-tag-cloud {{
    justify-content: center;
  }}
  .hub-action-grid {{
    grid-template-columns: 1fr;
    text-align: center;
  }}
  .hub-btn-group {{
    justify-content: center;
  }}
  .hub-features-grid {{
    grid-template-columns: 1fr;
  }}
  .hub-specs-grid {{
    grid-template-columns: 1fr;
  }}
  .hub-faq-a {{
    padding-left: 0;
  }}
}}

/* 暗色模式适配 */
html.dark .hub-page-container,
body.dark .hub-page-container,
[data-theme='dark'] .hub-page-container {{
  --deep-text: #f3f4f6;
  --btn-content: #9ca3af;
  --card-bg: rgba(30, 41, 59, 0.7);
  --line-color: rgba(255, 255, 255, 0.1);
  --btn-regular-bg: rgba(255, 255, 255, 0.08);
  --btn-regular-bg-hover: rgba(255, 255, 255, 0.15);
}}

html.dark .hub-qr-card,
body.dark .hub-qr-card,
[data-theme='dark'] .hub-qr-card {{
  background: rgba(30, 41, 59, 0.9);
}}

html.dark .hub-timeline-dot,
body.dark .hub-timeline-dot,
[data-theme='dark'] .hub-timeline-dot {{
  border-color: #1e293b;
}}

html.dark .hub-timeline-latest .hub-timeline-dot,
body.dark .hub-timeline-latest .hub-timeline-dot,
[data-theme='dark'] .hub-timeline-latest .hub-timeline-dot {{
  border-color: #1e293b;
}}
</style>
"""
    return page_html


if __name__ == "__main__":
    html_content = build_app_page_html()
    print(f"Generated dynamic HTML: {len(html_content)} characters")
