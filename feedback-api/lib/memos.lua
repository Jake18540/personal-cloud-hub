local http = require "resty.http"
local cjson = require "cjson.safe"

local _M = {}

local MEMOS_BASE_URL = "http://127.0.0.1:5230/api/v1"
local RW_TOKEN_PATH = "/usr/local/openresty/nginx/conf/conf.d/secrets/memos_feedback_rw.token"
local RO_TOKEN_PATH = "/usr/local/openresty/nginx/conf/conf.d/secrets/memos_feedback_ro.token"

local function read_token_file(path)
    local f = io.open(path, "r")
    if not f then return nil end
    local content = f:read("*l")
    f:close()
    if content and content ~= "" then
        return (content:gsub("^%s*(.-)%s*$", "%1"))
    end
    return nil
end

local function get_rw_token()
    local t = os.getenv("MEMOS_RW_TOKEN")
    if t and t ~= "" then return t end
    t = read_token_file(RW_TOKEN_PATH)
    if t and t ~= "" then return t end
    t = read_token_file("/etc/feedback-secrets/memos_feedback_rw.token")
    if t and t ~= "" then return t end
    return nil
end

local function get_ro_token()
    local t = os.getenv("MEMOS_RO_TOKEN")
    if t and t ~= "" then return t end
    t = read_token_file(RO_TOKEN_PATH)
    if t and t ~= "" then return t end
    t = read_token_file("/etc/feedback-secrets/memos_feedback_ro.token")
    if t and t ~= "" then return t end
    -- fallback to rw token if ro token not found
    return get_rw_token()
end

function _M.create_memo(content)
    local token = get_rw_token()
    if not token then
        return nil, "未配置 Memos 读写令牌", 500
    end

    local httpc = http.new()
    httpc:set_timeout(10000)

    local payload = cjson.encode({
        content = content,
        visibility = "PUBLIC"
    })

    local res, err = httpc:request_uri(MEMOS_BASE_URL .. "/memos", {
        method = "POST",
        body = payload,
        headers = {
            ["Authorization"] = "Bearer " .. token,
            ["Content-Type"] = "application/json"
        }
    })

    if not res then
        return nil, "连接 Memos 失败: " .. (err or "unknown"), 502
    end

    if res.status ~= 200 then
        return nil, "Memos 接口返回异常状态码: " .. res.status .. ", 响应: " .. (res.body or ""), 502
    end

    local data, err_json = cjson.decode(res.body)
    if not data then
        return nil, "解析 Memos 响应失败: " .. (err_json or ""), 502
    end

    return data
end

function _M.list_memos(page_size, page_token, filter)
    local token = get_ro_token()
    if not token then
        return nil, "未配置 Memos 只读令牌", 500
    end

    local httpc = http.new()
    httpc:set_timeout(10000)

    local qs = "pageSize=" .. tostring(page_size or 50)
    if page_token and page_token ~= "" then
        qs = qs .. "&pageToken=" .. ngx.escape_uri(page_token)
    end
    if filter and filter ~= "" then
        qs = qs .. "&filter=" .. ngx.escape_uri(filter)
    end

    local res, err = httpc:request_uri(MEMOS_BASE_URL .. "/memos?" .. qs, {
        method = "GET",
        headers = {
            ["Authorization"] = "Bearer " .. token
        }
    })

    if not res then
        return nil, "连接 Memos 失败: " .. (err or "unknown"), 502
    end

    if res.status ~= 200 then
        return nil, "Memos 接口返回异常状态码: " .. res.status, 502
    end

    local data, err_json = cjson.decode(res.body)
    if not data then
        return nil, "解析 Memos 响应失败: " .. (err_json or ""), 502
    end

    return data
end

-- ==============================================================================
-- Protobuf Varint 分页游标编解码器 (B1 修复：精准计算未消费 memo 偏移量)
-- ==============================================================================
local bit = require "bit"

local b64chars = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
local b64lookup = {}
for i = 1, #b64chars do
    b64lookup[b64chars:sub(i, i)] = i - 1
end

local function b64encode(data)
    if ngx and ngx.encode_base64 then
        return ngx.encode_base64(data)
    end
    local bytes = {data:byte(1, #data)}
    local result = {}
    local len = #bytes
    local i = 1
    while i <= len do
        local b1 = bytes[i]
        local b2 = bytes[i+1] or 0
        local b3 = bytes[i+2] or 0
        local triple = bit.bor(bit.lshift(b1, 16), bit.lshift(b2, 8), b3)
        table.insert(result, b64chars:sub(bit.rshift(triple, 18) + 1, bit.rshift(triple, 18) + 1))
        table.insert(result, b64chars:sub(bit.band(bit.rshift(triple, 12), 63) + 1, bit.band(bit.rshift(triple, 12), 63) + 1))
        if i + 1 <= len then
            table.insert(result, b64chars:sub(bit.band(bit.rshift(triple, 6), 63) + 1, bit.band(bit.rshift(triple, 6), 63) + 1))
        else
            table.insert(result, "=")
        end
        if i + 2 <= len then
            table.insert(result, b64chars:sub(bit.band(triple, 63) + 1, bit.band(triple, 63) + 1))
        else
            table.insert(result, "=")
        end
        i = i + 3
    end
    return table.concat(result)
end

local function b64decode(str)
    if ngx and ngx.decode_base64 then
        return ngx.decode_base64(str) or ""
    end
    str = str:gsub("[^A-Za-z0-9+/=]", "")
    local bytes = {}
    local len = #str
    local i = 1
    while i <= len do
        local c1 = b64lookup[str:sub(i, i)] or 0
        local c2 = b64lookup[str:sub(i+1, i+1)] or 0
        local p3 = str:sub(i+2, i+2)
        local p4 = str:sub(i+3, i+3)
        local c3 = (p3 ~= "=") and (b64lookup[p3] or 0) or 0
        local c4 = (p4 ~= "=") and (b64lookup[p4] or 0) or 0

        local triple = bit.bor(bit.lshift(c1, 18), bit.lshift(c2, 12), bit.lshift(c3, 6), c4)
        table.insert(bytes, string.char(bit.band(bit.rshift(triple, 16), 255)))
        if p3 ~= "=" then
            table.insert(bytes, string.char(bit.band(bit.rshift(triple, 8), 255)))
        end
        if p4 ~= "=" then
            table.insert(bytes, string.char(bit.band(triple, 255)))
        end
        i = i + 4
    end
    return table.concat(bytes)
end

function _M.encode_token(offset, limit)
    offset = offset or 0
    limit = limit or 50
    local function varint(n)
        local parts = {}
        while n > 127 do
            table.insert(parts, string.char(bit.bor(bit.band(n, 127), 128)))
            n = bit.rshift(n, 7)
        end
        table.insert(parts, string.char(bit.band(n, 127)))
        return table.concat(parts)
    end
    local raw = "\008" .. varint(offset) .. "\016" .. varint(limit)
    return b64encode(raw)
end

function _M.decode_token(tok)
    if not tok or tok == "" then return 0 end
    local raw = b64decode(tok)
    local offset = 0
    local i = 1
    local len = #raw
    while i <= len do
        local tag = raw:byte(i)
        local field_num = bit.rshift(tag, 3)
        local wire_type = bit.band(tag, 7)
        i = i + 1
        if wire_type == 0 then
            local val = 0
            local shift = 0
            while i <= len do
                local b = raw:byte(i)
                if not b then
                    break
                end
                i = i + 1
                val = bit.bor(val, bit.lshift(bit.band(b, 127), shift))
                if bit.band(b, 128) == 0 then
                    break
                end
                shift = shift + 7
            end
            if field_num == 1 then
                offset = val
            end
        else
            break
        end
    end
    return offset
end

return _M
