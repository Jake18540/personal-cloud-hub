# Nginx / OpenResty 站点配置文件

本目录归档生产服务器（VPS）OpenResty 网关的所有反向代理与频控配置文件，对应 VPS 上的 `/opt/1panel/www/conf.d/` 目录。

## 文件索引

| 配置文件 | 对应域名 / 作用 | 说明 |
|---|---|---|
| `00-global-limits.conf` | 全局限流、共享内存区与 WebSocket 映射（HTTP 级） | 定义 `feedback_write`（3r/m）、`feedback_read`（60r/m）限流 zone、`feedback_cache` 共享内存字典，以及自包含的 `$hub_connection_upgrade` 映射（不依赖面板全局 `nginx.conf` 中的 `$connection_upgrade`） |
| `example.com.conf` | `example.com` | 主站与 Halo 博客反向代理、HSTS、反馈公开 API 路由及 `/api/v1/` 后端兼容代理（网页端 `/todo` 与 `/api/public/todos`、`/api/vikunja/` 已下线） |
| `todo.example.com.conf` | `todo.example.com` | Vikunja 待办后端 API（`/api/`）与 TLS 配置（网页端 UI 已关闭，根路径仅保留健康探针响应） |
| `memos.example.com.conf` | `memos.example.com` | Memos 碎片便签服务反向代理与安全隔离 |
| `notice.example.com.conf` | `notice.example.com` | 远程通知与弹窗公告管理后台反向代理 |
| `magpie.example.com.conf` | `magpie.example.com` | AI 生产力网关（DeepSeek 模型路由）反向代理 |
| `ai.example.com.conf` | `ai.example.com` | AI 免密托管代理端点与访问控制 |
| `kuma.example.com.conf` | `kuma.example.com` | Uptime Kuma 运行监控与状态探活反向代理 |

> 📌 **全局配置前缀说明**：`00-global-limits.conf` 并非站点虚拟主机（Server Block），而是置于 HTTP 上下文的全局限流与共享内存定义。命名以 `00-` 开头是为了确保在 OpenResty 按字母顺序 `include conf.d/*.conf;` 加载时最优先初始化，避免各下游站点在引用 `limit_req zone=feedback_write` 时报未定义错误。

---

## ⚠️ 生产环境改名部署与硬门禁规范（规避 W7 缺陷）

因历史提交将原有的 `00_feedback_limit.conf` 重命名为 `00-global-limits.conf`，若在生产环境直接进行目录全量复制或 `rsync`，将导致新旧文件同时存在于 `/usr/local/openresty/nginx/conf/conf.d/` 或 `/opt/1panel/www/conf.d/`，进而触发 `nginx: [emerg] duplicate zone "feedback_write"`，导致配置重载（reload）失败！

### 规范部署操作流程
1. **清理旧命名文件**：
   ```bash
   rm -f /usr/local/openresty/nginx/conf/conf.d/00_feedback_limit.conf \
         /opt/1panel/www/conf.d/00_feedback_limit.conf
   ```
2. **复制新配置文件**：
   ```bash
   cp nginx/00-global-limits.conf /usr/local/openresty/nginx/conf/conf.d/
   ```
3. **前置语法硬校验（必须执行）**：
   ```bash
   nginx -t
   ```
   **严格注意**：仅当 `nginx -t` 返回 `syntax is ok` 且 `test is successful`（退出码为 0）时，方可执行 `nginx -s reload`。禁止未经测试直接热重载！
