# 运维与自动化发布脚本

本目录归档云端门户更新、客户端下载页同步、公告推送与反馈快照等自动化脚本。

## 脚本分类与职责清单

### 1. 发布与门户渲染流水线 (Python)
由本地发布流水线 `./publish_app.sh` 触发，或在更新门户与公告时独立执行：

| 脚本文件 | 作用说明 | 触发时机 / 调用链 |
|---|---|---|
| `deploy_app_page.py` | 客户端官网发布单页自动渲染并写入 Halo 数据库 | `./publish_app.sh` 发布新版本时自动调用 |
| `create_app_page.py` | 读取 `version.json` 生成现代化 M3 风格客户端发布页 HTML | `deploy_app_page.py` 内部模块引用 |
| `deploy_portal_page.py` | 聚合服务导航门户自动化生成并部署至博客单页 | `./publish_app.sh` 发布新版本时自动调用 |
| `create_portal_page.py` | 生成聚合服务导航门户（博客、待办、便签、监控）HTML 模板 | `deploy_portal_page.py` 内部模块引用 |
| `deploy_notice.py` | 向生产环境推送全网弹窗公告或浮条通知（更新 `app/notice.json`） | 发布新版本自动调用，或在紧急维护时手动执行 |

### 2. 云端运维守护脚本 (Shell)
属于服务端常驻运行脚本，用于维持云端接口与公开快照的实时同步：

| 脚本文件 | 作用说明 | 部署路径与调度方式 |
|---|---|---|
| `feedback_snapshot.sh` | 从本地反馈接口拉取最新反馈并原子落盘至 `/app/feedback.json` | 部署到 VPS 的 `/data/scripts/feedback_snapshot.sh`，由系统 cron 定时任务 (`*/5 * * * *`) 每 5 分钟自动轮询执行 |

> 📌 **服务端三件套协同说明**：
> `feedback_snapshot.sh` 与本仓库中的 [`nginx/`](../nginx/)（网关反代与频控）、[`feedback-api/`](../feedback-api/)（OpenResty Lua 接口逻辑）共同构成反馈系统的**服务端三件套**：
> 1. 用户通过 App 提交反馈至 OpenResty 网关（由 `nginx/00-global-limits.conf` 限流保护）；
> 2. `feedback-api/` Lua 脚本校验合法性并追加保存至服务端本地存储；
> 3. `feedback_snapshot.sh` 定时生成带 ETag 缓存的脱敏快照 `feedback.json`，供前端或公开只读访问。
