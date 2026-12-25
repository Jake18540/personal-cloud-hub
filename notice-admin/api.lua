-- LiuKoushuiHub 动态公告发布管理 API (OpenResty Native Lua)
local cjson = require "cjson.safe"

-- 跨域资源共享 (CORS) 响应头（仅允许受信任管理域，不再对任意来源回显通配符）
local ALLOWED_ORIGINS = {
    ["https://notice.example.com"] = true,
    ["https://example.com"] = true,
}
local req_origin = ngx.req.get_headers()["Origin"]
if type(req_origin) == "string" and ALLOWED_ORIGINS[req_origin] then
    ngx.header["Access-Control-Allow-Origin"] = req_origin
    ngx.header["Vary"] = "Origin"
end
ngx.header["Access-Control-Allow-Methods"] = "GET, POST, DELETE, OPTIONS"
ngx.header["Access-Control-Allow-Headers"] = "Content-Type, X-Notice-Token"
ngx.header["Content-Type"] = "application/json; charset=utf-8"

local method = ngx.req.get_method()
if method == "OPTIONS" then
    ngx.status = 204
    ngx.exit(204)
end

local NOTICE_FILE = "/usr/share/nginx/html/app/notice.json"
local PRIMARY_SECRET_KEY_FILE = "/www/conf.d/secrets/notice_admin.key"
local LEGACY_SECRET_KEY_FILE = "/usr/share/nginx/html/notice-admin/secret.key"

local function opt_nonempty_str(val)
    if type(val) ~= "string" or val == "" then
        return nil
    end
    return val
end

local function empty_notice_config(version)
    return {
        version = tonumber(version) or 1,
        notices = cjson.empty_array
    }
end

local function normalize_notice_config(data)
    if type(data) ~= "table" then
        return empty_notice_config(1)
    end
    local notices = data.notices
    if type(notices) ~= "table" or #notices == 0 then
        notices = cjson.empty_array
    end
    return {
        version = tonumber(data.version) or 1,
        notices = notices
    }
end

local tmp_seq = 0
local function build_unique_tmp_path()
    tmp_seq = (tmp_seq + 1) % 1000000
    local pid = (ngx and ngx.worker and ngx.worker.pid and ngx.worker.pid()) or 0
    local now_part = (ngx and ngx.now and string.format("%.6f", ngx.now())) or tostring(os.time())
    return NOTICE_FILE .. ".tmp." .. tostring(pid) .. "." .. now_part .. "." .. tostring(tmp_seq)
end

local function write_notice_config(config_tbl)
    local json_str, enc_err = cjson.encode(config_tbl)
    if not json_str then
        return nil, "JSON 编码失败: " .. tostring(enc_err)
    end

    local tmp_file = build_unique_tmp_path()
    local f, open_err = io.open(tmp_file, "w")
    if not f then
        return nil, "无法创建临时公告文件: " .. tostring(open_err)
    end

    local ok_write, write_err = f:write(json_str)
    local ok_close, close_err = f:close()
    if not ok_write then
        os.remove(tmp_file)
        return nil, "写入临时公告文件失败: " .. tostring(write_err)
    end
    if not ok_close then
        os.remove(tmp_file)
        return nil, "关闭临时公告文件失败: " .. tostring(close_err)
    end

    local ok_rename, ren_err = os.rename(tmp_file, NOTICE_FILE)
    if not ok_rename then
        os.remove(tmp_file)
        return nil, "文件覆盖失败: " .. tostring(ren_err)
    end

    return json_str, nil
end

local function generate_notice_id(parts)
    local canonical = table.concat(parts, "\0")
    -- Two independent exact-integer 32-bit rolling hashes (< 2^53) for collision resistance
    local h1 = 2166136261
    local h2 = 5381
    for i = 1, #canonical do
        local b = string.byte(canonical, i)
        h1 = (h1 * 131 + b + 1) % 4294967296
        h2 = (h2 * 65599 + b + 17) % 4294967296
    end
    return string.format("notice_%08x%08x", h1, h2)
end

-- 获取当前生效的管理员 Token (优先从 Web 根目录外的 secrets 目录读取，跳过空行与 # 注释行)
local function get_configured_secret()
    for _, path in ipairs({ PRIMARY_SECRET_KEY_FILE, LEGACY_SECRET_KEY_FILE }) do
        local f = io.open(path, "r")
        if f then
            local token = nil
            local raw = f:read("*a")
            f:close()
            if type(raw) == "string" then
                for line in raw:gmatch("[^\r\n]+") do
                    local trimmed = line:match("^%s*(.-)%s*$")
                    if trimmed and trimmed ~= "" and trimmed:sub(1, 1) ~= "#" then
                        token = trimmed
                        break
                    end
                end
            end
            if token and token ~= "" then
                return token
            end
        end
    end
    return nil
end

-- 恒定时间字符串比较，降低时序侧信道风险
local function const_time_eq(a, b)
    if type(a) ~= "string" or type(b) ~= "string" then
        return false
    end
    local len_a = #a
    local len_b = #b
    local max_len = (len_a > len_b) and len_a or len_b
    local diff = (len_a == len_b) and 0 or 1
    for i = 1, max_len do
        local ca = (i <= len_a) and string.byte(a, i) or 0
        local cb = (i <= len_b) and string.byte(b, i) or 0
        diff = diff + ((ca ~= cb) and 1 or 0)
    end
    return diff == 0
end

-- 校验 Token（仅允许请求头 X-Notice-Token，禁止 query 参数避免令牌泄露到日志/Referer）
local function verify_auth()
    local headers = ngx.req.get_headers()
    local client_token = headers["X-Notice-Token"]
    if type(client_token) == "table" then
        client_token = nil
    end

    local server_token = get_configured_secret()
    if not server_token or server_token == "" or not const_time_eq(client_token, server_token) then
        ngx.status = 401
        ngx.say(cjson.encode({
            code = 401,
            message = "管理员授权令牌无效或服务端未配置密钥，请联系管理员配置 secret.key"
        }))
        ngx.exit(401)
    end
end

-- 仅归一化真实换行符 CRLF/CR -> LF，保留原文中的字面量 \n、\r\n、/n 等字符
local function sanitize_notice_content(text)
    if type(text) ~= "string" or text == "" then return "" end

    text = string.gsub(text, "\r\n", "\n")
    text = string.gsub(text, "\r", "\n")
    return text
end

-- 读取请求体：优先读内存缓冲，超出 client_body_buffer_size 落盘时回退读取 get_body_file()
local function read_request_body()
    ngx.req.read_body()
    local body_data = ngx.req.get_body_data()
    if body_data and body_data ~= "" then
        return body_data, nil
    end

    if ngx.req.get_body_file then
        local body_file = ngx.req.get_body_file()
        if body_file and body_file ~= "" then
            local f, open_err = io.open(body_file, "rb")
            if not f then
                return nil, "读取请求体临时文件失败: " .. tostring(open_err)
            end
            local data, read_err = f:read("*a")
            f:close()
            if data == nil then
                return nil, "读取请求体临时文件失败: " .. tostring(read_err)
            end
            return data, nil
        end
    end

    return body_data, nil
end

-- GET: 获取当前公告配置与状态
if method == "GET" then
    local f = io.open(NOTICE_FILE, "r")
    if not f then
        ngx.say(cjson.encode({
            code = 0,
            message = "暂无活跃公告",
            data = empty_notice_config(1)
        }))
        ngx.exit(200)
    end

    local content = f:read("*a")
    f:close()

    local decoded = (content and content ~= "") and cjson.decode(content) or nil
    local data = normalize_notice_config(decoded)

    ngx.say(cjson.encode({
        code = 0,
        message = "Success",
        data = data
    }))
    ngx.exit(200)

-- DELETE: 一键下线/清空所有线上公告
elseif method == "DELETE" then
    verify_auth()

    local empty_data = empty_notice_config(1)
    local _, write_err = write_notice_config(empty_data)
    if write_err then
        ngx.status = 500
        ngx.say(cjson.encode({ code = 500, message = write_err }))
        ngx.exit(500)
    end

    ngx.say(cjson.encode({
        code = 0,
        message = "所有线上公告已成功下线清空",
        data = empty_data
    }))
    ngx.exit(200)

-- POST: 发布或更新公告（默认按 id 合并保留其余活跃公告，传 replace=true 时整表替换）
elseif method == "POST" then
    verify_auth()

    local body_data, body_read_err = read_request_body()
    if body_read_err then
        ngx.status = 500
        ngx.say(cjson.encode({ code = 500, message = body_read_err }))
        ngx.exit(500)
    end
    if not body_data or body_data == "" then
        ngx.status = 400
        ngx.say(cjson.encode({ code = 400, message = "请求体不能为空" }))
        ngx.exit(400)
    end

    local payload = cjson.decode(body_data)
    if type(payload) ~= "table" then
        ngx.status = 400
        ngx.say(cjson.encode({ code = 400, message = "JSON 格式解析失败" }))
        ngx.exit(400)
    end

    local raw_title = type(payload.title) == "string" and payload.title:match("^%s*(.-)%s*$") or ""
    if raw_title == "" then
        ngx.status = 400
        ngx.say(cjson.encode({ code = 400, message = "公告标题 (title) 为必填项" }))
        ngx.exit(400)
    end

    local _, title_char_len = raw_title:gsub("[^\128-\191]", "")
    if title_char_len > 40 then
        ngx.status = 400
        ngx.say(cjson.encode({ code = 400, message = "公告标题不能超过 40 个字符" }))
        ngx.exit(400)
    end
    payload.title = raw_title

    local clean_content = sanitize_notice_content(payload.content)
    if #clean_content > 65536 then
        ngx.status = 400
        ngx.say(cjson.encode({ code = 400, message = "公告正文长度不能超过 65536 字节" }))
        ngx.exit(400)
    end
    local VALID_NOTICE_TYPES = { DIALOG = true, BANNER = true, FORCE_UPDATE = true, SILENT = true }
    local notice_type = opt_nonempty_str(payload.type) or "DIALOG"
    if not VALID_NOTICE_TYPES[notice_type] then
        ngx.status = 400
        ngx.say(cjson.encode({ code = 400, message = "type 枚举值无效" }))
        ngx.exit(400)
    end
    local priority = math.floor(tonumber(payload.priority) or 100)
    if priority < 0 or priority > 10000 then
        ngx.status = 400
        ngx.say(cjson.encode({ code = 400, message = "priority 需在 0 至 10000 之间" }))
        ngx.exit(400)
    end
    local VALID_FREQUENCIES = { ONCE = true, ONCE_PER_DAY = true, ONCE_PER_VERSION = true, ALWAYS = true }
    local frequency = opt_nonempty_str(payload.frequency) or "ONCE"
    if not VALID_FREQUENCIES[frequency] then
        ngx.status = 400
        ngx.say(cjson.encode({ code = 400, message = "frequency 枚举值无效" }))
        ngx.exit(400)
    end

    -- 按钮动作配置（严格按 string 类型与安全协议校验）
    local function is_safe_url(u, allow_hub)
        if type(u) ~= "string" then return false end
        local lower = u:lower()
        if lower:sub(1, 8) == "https://" or lower:sub(1, 7) == "http://" then
            return true
        end
        if allow_hub and lower:sub(1, 6) == "hub://" then
            return true
        end
        return false
    end

    local actions = {}
    local action_url = opt_nonempty_str(payload.actionUrl)
    if action_url and not is_safe_url(action_url, true) then
        ngx.status = 400
        ngx.say(cjson.encode({ code = 400, message = "actionUrl 仅允许 https://、http:// 或 hub:// 协议" }))
        ngx.exit(400)
    end
    local action_text = opt_nonempty_str(payload.actionText) or "我知道了"

    if action_url then
        local action_type = "OPEN_URL"
        if string.sub(action_url, 1, 6) == "hub://" then
            action_type = "NAVIGATE_PAGE"
        end
        table.insert(actions, {
            text = action_text,
            actionType = action_type,
            actionUrl = action_url,
            isPrimary = true
        })
        table.insert(actions, {
            text = "关闭",
            actionType = "DISMISS",
            actionUrl = "",
            isPrimary = false
        })
    else
        table.insert(actions, {
            text = action_text,
            actionType = "DISMISS",
            actionUrl = "",
            isPrimary = true
        })
    end

    -- 过滤规则（时间窗口格式严格校验，非法格式拒绝写入以防客户端 fail-open/失效）
    local function is_valid_timestamp_str(raw)
        if type(raw) ~= "string" then return false end
        local s = raw:match("^%s*(.-)%s*$")
        local y, m, d, hh, mm, ss, tz = s:match("^(%d%d%d%d)%-(%d%d)%-(%d%d)[Tt ](%d%d):(%d%d):?(%d?%d?)%.?%d*(.*)$")
        if not y then return false end
        local yn, mn, dn = tonumber(y), tonumber(m), tonumber(d)
        local hhn, mmn, ssn = tonumber(hh), tonumber(mm), (ss ~= "" and tonumber(ss) or 0)
        local max_days = ({ 31, 28, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31 })[mn] or 0
        if mn == 2 and ((yn % 4 == 0 and yn % 100 ~= 0) or (yn % 400 == 0)) then
            max_days = 29
        end
        if not (yn >= 1970 and mn >= 1 and mn <= 12 and dn >= 1 and dn <= max_days and hhn <= 23 and mmn <= 59 and ssn <= 59) then
            return false
        end
        if tz == "" or tz == "Z" or tz == "z" then
            return true
        end
        local off_h, off_m = tz:match("^[+-](%d%d):?(%d%d)$")
        return off_h ~= nil and tonumber(off_h) <= 23 and tonumber(off_m) <= 59
    end

    local filter_dict = {
        platforms = { "ANDROID" }
    }
    if payload.minVersionCode and type(payload.minVersionCode) == "number" then
        filter_dict.minVersionCode = payload.minVersionCode
    end
    if payload.maxVersionCode and type(payload.maxVersionCode) == "number" then
        filter_dict.maxVersionCode = payload.maxVersionCode
    end
    local start_time_str = opt_nonempty_str(payload.startTime)
    if start_time_str then
        if not is_valid_timestamp_str(start_time_str) then
            ngx.status = 400
            ngx.say(cjson.encode({ code = 400, message = "startTime 时间格式无效，请使用 ISO-8601 格式" }))
            ngx.exit(400)
        end
        filter_dict.startTime = start_time_str:match("^%s*(.-)%s*$")
    end
    local end_time_str = opt_nonempty_str(payload.endTime)
    if end_time_str then
        if not is_valid_timestamp_str(end_time_str) then
            ngx.status = 400
            ngx.say(cjson.encode({ code = 400, message = "endTime 时间格式无效，请使用 ISO-8601 格式" }))
            ngx.exit(400)
        end
        filter_dict.endTime = end_time_str:match("^%s*(.-)%s*$")
    end

    local image_url = opt_nonempty_str(payload.imageUrl)
    if image_url and not is_safe_url(image_url, false) then
        ngx.status = 400
        ngx.say(cjson.encode({ code = 400, message = "imageUrl 仅允许 https:// 或 http:// 协议" }))
        ngx.exit(400)
    end

    local explicit_id = type(payload.id) == "string" and payload.id:match("^%s*(.-)%s*$") or ""
    local notice_id = explicit_id ~= "" and explicit_id or generate_notice_id({
        tostring(notice_type),
        tostring(priority),
        tostring(frequency),
        tostring(payload.title),
        tostring(clean_content),
        tostring(image_url or ""),
        tostring(action_text),
        tostring(action_url or ""),
        tostring(filter_dict.minVersionCode or ""),
        tostring(filter_dict.maxVersionCode or ""),
        tostring(filter_dict.startTime or ""),
        tostring(filter_dict.endTime or "")
    })

    local notice_item = {
        id = notice_id,
        priority = priority,
        type = notice_type,
        title = payload.title,
        content = clean_content,
        imageUrl = image_url,
        frequency = frequency,
        filter = filter_dict,
        actions = actions
    }

    local merged_notices = {}
    local next_version = tonumber(payload.version) or 1
    if payload.replace ~= true then
        local existing_f, read_err = io.open(NOTICE_FILE, "r")
        if existing_f then
            local raw = existing_f:read("*a")
            existing_f:close()
            if raw and raw:match("%S") then
                local existing_data, dec_err = cjson.decode(raw)
                if type(existing_data) ~= "table" then
                    ngx.status = 500
                    ngx.say(cjson.encode({
                        code = 500,
                        message = "读取现有公告配置失败，已中止覆盖写入: " .. tostring(dec_err or "格式无效")
                    }))
                    ngx.exit(500)
                end
                if not payload.version then
                    next_version = tonumber(existing_data.version) or 1
                end
                if type(existing_data.notices) == "table" then
                    for _, item in ipairs(existing_data.notices) do
                        if type(item) == "table" and item.id ~= notice_item.id then
                            table.insert(merged_notices, item)
                        end
                    end
                end
            end
        elseif read_err and not tostring(read_err):lower():find("no such file", 1, true) then
            ngx.status = 500
            ngx.say(cjson.encode({
                code = 500,
                message = "读取现有公告文件失败，已中止覆盖写入: " .. tostring(read_err)
            }))
            ngx.exit(500)
        end
    end
    table.insert(merged_notices, 1, notice_item)

    local final_config = {
        version = next_version,
        notices = merged_notices
    }

    local _, write_err = write_notice_config(final_config)
    if write_err then
        ngx.status = 500
        ngx.say(cjson.encode({ code = 500, message = write_err }))
        ngx.exit(500)
    end

    ngx.say(cjson.encode({
        code = 0,
        message = "🎉 公告已成功一键发布上线！客户端进入前台时将自动拉取呈现",
        data = final_config
    }))
    ngx.exit(200)

else
    ngx.status = 405
    ngx.say(cjson.encode({ code = 405, message = "不支持的 HTTP 方法" }))
    ngx.exit(405)
end
