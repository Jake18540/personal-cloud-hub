# Feedback Gateway (OpenResty Native Lua)

LiukoushuiHub 公开问题反馈网关。

- 路径: `/usr/share/nginx/html/feedback-api` (宿主: `/opt/1panel/apps/openresty/openresty/root/feedback-api`)
- 入口: `api.lua`
- 端点:
  - `POST /api/public/feedback`: 匿名/免密提交用户反馈，安全校验敏感词与限流，格式化写入 Memos 服务端。
  - `GET /api/public/feedback`: 统一公开读取反馈列表，支持状态、类型与增量时间过滤，30s 缓存与 ETag。
  - `GET /app/feedback.json`: 5 分钟定时快照，供 Agent 或第三方免鉴权零依赖读取。
