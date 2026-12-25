-- LiuKoushuiHub 问题反馈公开 API (OpenResty Native Lua 驱动)
local _FB_PKG_PATH = "/usr/share/nginx/html/feedback-api/?.lua;/usr/share/nginx/html/feedback-api/lib/?.lua;"
if not package.path:find(_FB_PKG_PATH, 1, true) then
    package.path = _FB_PKG_PATH .. package.path
end

local function single_arg(v)
    if type(v) == "table" then
        v = v[1]
    end
    if type(v) ~= "string" then
        return nil
    end
    return v
end

local cjson = require "cjson.safe"
local json = require "json"
local validate = require "validate"
local memos = require "memos"
local parse = require "parse"

-- CORS Headers
ngx.header["Access-Control-Allow-Origin"] = "*"
ngx.header["Access-Control-Allow-Methods"] = "GET, POST, OPTIONS"
ngx.header["Access-Control-Allow-Headers"] = "Content-Type, X-Client-Version, If-None-Match"
ngx.header["Access-Control-Expose-Headers"] = "ETag"
ngx.header["Content-Type"] = "application/json; charset=utf-8"

local method = ngx.req.get_method()

-- Handle OPTIONS preflight
if method == "OPTIONS" then
    ngx.status = 204
    ngx.exit(204)
end

-- Generate unique request id for tracing
local request_id = "fb-" .. os.date("!%Y%m%d-%H%M%S") .. "-" .. string.sub(ngx.md5((ngx.var.remote_addr or "") .. ngx.now()), 1, 4)

-- Shared dictionary for idempotency and caching
local cache = ngx.shared.feedback_cache

--------------------------------------------------------------------------------
-- POST: 提交反馈
--------------------------------------------------------------------------------
if method == "POST" then
    ngx.req.read_body()
    local body_raw = ngx.req.get_body_data()
    if not body_raw or body_raw == "" then
        local file_name = ngx.req.get_body_file()
        if file_name then
            local f = io.open(file_name, "r")
            if f then
                body_raw = f:read("*a")
                f:close()
            end
        end
    end

    if not body_raw or body_raw == "" then
        json.error(400, 40001, "请求体不能为空", nil, request_id)
    end

    if string.len(body_raw) > 32768 then
        json.error(413, 41301, "请求体超出 32KB 大小限制", nil, request_id)
    end

    local raw_data, err_json = cjson.decode(body_raw)
    if type(raw_data) ~= "table" then
        json.error(400, 40001, "非法 JSON 格式: " .. (err_json or ""), nil, request_id)
    end

    local cleaned, err_msg, field, err_code = validate.validate_post_request(raw_data)
    if not cleaned then
        json.error(400, err_code or 40001, err_msg, field, request_id)
    end

    -- 幂等校验与防重原子锁 (优先使用客户端离线队列注入的 clientSyncKey)
    local idemp_key = nil
    if cleaned.clientSyncKey and cleaned.clientSyncKey ~= "" then
        idemp_key = "idemp:fb:sync:" .. cleaned.clientSyncKey
    elseif cleaned.clientId and cleaned.clientId ~= "" and cleaned.clientTime and cleaned.clientTime ~= "" then
        idemp_key = "idemp:fb:" .. cleaned.clientId .. ":" .. cleaned.clientTime
    end

    if idemp_key and cache then
        local ok = cache:add(idemp_key, "pending", 30)
        if not ok then
            local cached_str = cache:get(idemp_key)
            if cached_str == "pending" then
                ngx.header["Retry-After"] = "3"
                json.error(429, 42901, "反馈正在提交中，请稍后重试", nil, request_id)
            elseif cached_str then
                local cached_resp = cjson.decode(cached_str)
                if cached_resp then
                    cached_resp.duplicate = true
                    ngx.header["X-Cache"] = "HIT"
                    ngx.header["X-Idempotent-Replay"] = "true"
                    json.send(200, cached_resp)
                end
            end
            local retry_ok = cache:add(idemp_key, "pending", 30)
            if not retry_ok then
                ngx.header["Retry-After"] = "3"
                json.error(429, 42901, "反馈正在提交中，请稍后重试", nil, request_id)
            end
        end
    end

    -- 格式化 Markdown 正文
    local memo_content = parse.format_memo_content(cleaned)

    -- 调用 Memos 创建
    local memo_res, memo_err, http_status = memos.create_memo(memo_content)
    if not memo_res then
        -- 针对上游 5xx 或网络超时异常保留短时 pending 锁 (10s)，防止客户端重试并发重复落库 (W4 保护)
        if idemp_key and cache and http_status and http_status >= 500 then
            cache:set(idemp_key, "pending", 10)
        elseif idemp_key and cache then
            cache:delete(idemp_key)
        end
        json.error(http_status or 502, 50201, memo_err or "Memos 服务创建失败", nil, request_id)
    end

    local short_id = memo_res.name:match("memos/(.+)") or memo_res.name
    local public_url = "https://memos.example.com/m/" .. short_id

    local resp_data = {
        code = 0,
        message = "ok",
        api_version = 1,
        request_id = request_id,
        data = {
            id = memo_res.name,
            url = public_url,
            status = "open",
            created_at = memo_res.createTime or os.date("!%Y-%m-%dT%H:%M:%SZ")
        }
    }

    -- 写入幂等缓存 (延长至 24 小时 = 86400 秒，保障离线队列跨时段重试不重写)
    if idemp_key and cache then
        cache:set(idemp_key, cjson.encode(resp_data), 86400)
    end

    json.send(200, resp_data)
end

--------------------------------------------------------------------------------
-- GET: 获取反馈列表
--------------------------------------------------------------------------------
if method == "GET" then
    local args = ngx.req.get_uri_args()
    local limit = tonumber(single_arg(args["limit"])) or 50
    if limit < 1 then limit = 1 end
    if limit > 100 then limit = 100 end

    local cursor = single_arg(args["cursor"])
    local filter_status = single_arg(args["status"])
    local filter_type = single_arg(args["type"])
    local filter_since = single_arg(args["since"])

    local items = {}
    local latest_updated = "1970-01-01T00:00:00Z"
    local start_time = ngx.now()
    local time_budget = 3.0 -- 最多 3.0 秒时延预算，防止超时 (W2)
    local base_offset = memos.decode_token(cursor)
    local current_offset = base_offset
    local current_cursor = cursor
    local next_cursor = nil
    local max_fetch_rounds = 10
    local rounds = 0

    -- 循环拉取并过滤，凑满 limit 条或遍历至末尾 (B1/B2 修复)
    while #items < limit and rounds < max_fetch_rounds do
        if (ngx.now() - start_time) > time_budget then
            break
        end
        rounds = rounds + 1

        local fetch_size = math.max(limit, 20)
        if fetch_size > 100 then fetch_size = 100 end

        local memos_res, memos_err, http_status = memos.list_memos(fetch_size, current_cursor)
        if not memos_res then
            json.error(http_status or 502, 50201, memos_err or "Memos 服务读取失败", nil, request_id)
        end

        local raw_memos = memos_res.memos or {}
        local num_raw = #raw_memos
        if num_raw == 0 then
            next_cursor = nil
            break
        end

        local consumed_in_page = 0
        local page_interrupted = false

        for idx, m in ipairs(raw_memos) do
            consumed_in_page = idx
            if parse.is_feedback_memo(m) then
                local item = parse.parse_memo(m)
                local match = true

                if filter_status and filter_status ~= "" and item.status ~= filter_status then
                    match = false
                end
                if filter_type and filter_type ~= "" and item.type ~= filter_type then
                    match = false
                end
                if filter_since and filter_since ~= "" and (not item.created_at or item.created_at <= filter_since) then
                    match = false
                end

                if match then
                    -- 公开快照脱敏：联系方式仅保留在站长私有 Memos，不随公开 GET 暴露
                    item.contact = nil
                    table.insert(items, item)
                    if item.updated_at and item.updated_at > latest_updated then
                        latest_updated = item.updated_at
                    end
                    if #items >= limit then
                        page_interrupted = true
                        break
                    end
                end
            end
        end

        -- 判断游标推进与终止状态 (B1 修复核心：精准计算未消费 memo 的偏移量)
        local end_of_upstream = (not memos_res.nextPageToken or memos_res.nextPageToken == "")
        if page_interrupted then
            -- 当前批次中途命中 limit 退出：下一游标必须精确锚定在当前已消费条目的下一个
            local total_consumed = current_offset + consumed_in_page
            if end_of_upstream and consumed_in_page >= num_raw then
                next_cursor = nil
            else
                next_cursor = memos.encode_token(total_consumed, fetch_size)
            end
            break
        elseif end_of_upstream then
            -- 批次已完全扫完且上游已无后续
            next_cursor = nil
            break
        else
            -- 批次已完全扫完，且未凑满 limit，继续拉取下一批次
            current_offset = current_offset + num_raw
            current_cursor = memos_res.nextPageToken
            next_cursor = current_cursor
        end
    end

    -- 生成 ETag 与缓存头（纳入查询参数、游标及全量条目摘要，避免编辑旧条目或切换筛选时 304 误命中）
    local count = #items
    local etag_parts = {
        tostring(cursor or ""),
        tostring(limit),
        tostring(filter_status or ""),
        tostring(filter_type or ""),
        tostring(filter_since or ""),
        tostring(next_cursor or ""),
        latest_updated,
        tostring(count)
    }
    for _, it in ipairs(items) do
        table.insert(etag_parts, tostring(it.id or "") .. ":" .. tostring(it.updated_at or "") .. ":" .. tostring(it.status or ""))
    end
    local etag = ngx.md5(table.concat(etag_parts, "|"))
    local if_none_match = ngx.req.get_headers()["If-None-Match"]

    ngx.header["ETag"] = '"' .. etag .. '"'
    ngx.header["Cache-Control"] = "public, max-age=30"

    if if_none_match and (if_none_match == etag or if_none_match == '"' .. etag .. '"') then
        ngx.status = 304
        ngx.exit(304)
    end

    local resp_items = (count == 0) and json.empty_array or items

    local resp = {
        code = 0,
        api_version = 1,
        updated_at = (latest_updated ~= "1970-01-01T00:00:00Z") and latest_updated or os.date("!%Y-%m-%dT%H:%M:%SZ"),
        count = count,
        next_cursor = next_cursor,
        items = resp_items
    }

    json.send(200, resp)
end

-- Other methods: 405 Method Not Allowed
json.error(405, 40501, "Method Not Allowed", nil, request_id)
