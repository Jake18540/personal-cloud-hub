local _M = {}

local VALID_TYPES = {
    bug = true,
    feature = true,
    ux = true,
    other = true
}

local VALID_SEVERITIES = {
    low = true,
    medium = true,
    high = true,
    critical = true
}

local VALID_TABS = {
    todo = true,
    memos = true,
    blog = true,
    settings = true,
    other = true
}

-- UTF-8 character length (counting code points, not bytes)
local function utf8_len(s)
    if not s then return 0 end
    local len = 0
    for _ in string.gmatch(s, "([%z\1-\127\194-\244][\128-\191]*)") do
        len = len + 1
    end
    return len
end

-- Strip control characters: ASCII 0-31 (except \r, \n, \t) and 127
function _M.strip_control_chars(s)
    if not s or type(s) ~= "string" then return s end
    return (s:gsub("[%c]", function(c)
        if c == "\n" or c == "\r" or c == "\t" then
            return c
        end
        return ""
    end))
end

-- Anti-injection: convert half-width # to full-width ＃
function _M.sanitize_hashes(s)
    if not s or type(s) ~= "string" then return s end
    return (s:gsub("#", "＃"))
end

-- Sensitive credential check
-- Patterns: tk_[0-9a-f]{20,}, sk-[A-Za-z0-9_-]{20,}, pat_[A-Za-z0-9._-]{20,}, memos_pat_[A-Za-z0-9_-]{20,}, BEGIN ... PRIVATE KEY
function _M.check_sensitive(s)
    if not s or type(s) ~= "string" then return false end
    
    if ngx.re.find(s, "tk_[0-9a-fA-F]{20,}", "io") then return true end
    if ngx.re.find(s, "sk-[A-Za-z0-9_-]{20,}", "io") then return true end
    if ngx.re.find(s, "pat_[A-Za-z0-9._-]{20,}", "io") then return true end
    if ngx.re.find(s, "memos_pat_[A-Za-z0-9_-]{20,}", "io") then return true end
    if ngx.re.find(s, "-----BEGIN [A-Z ]*PRIVATE KEY-----", "io") then return true end
    
    return false
end

function _M.validate_post_request(raw)
    if type(raw) ~= "table" then
        return nil, "请求体必须为合法 JSON 对象", nil, 40001
    end

    -- 1. type (必填)
    local f_type = raw["type"]
    if not f_type or type(f_type) ~= "string" or not VALID_TYPES[f_type] then
        return nil, "type 字段必须为 bug / feature / ux / other 之一", "type", 40001
    end

    -- 2. severity (选填，默认 medium)
    local f_severity = raw["severity"]
    if f_severity and type(f_severity) == "string" and f_severity ~= "" then
        if not VALID_SEVERITIES[f_severity] then
            return nil, "severity 字段必须为 low / medium / high / critical 之一", "severity", 40001
        end
    else
        f_severity = "medium"
    end

    -- 3. title (必填, 4-200 字)
    local f_title = raw["title"]
    if not f_title or type(f_title) ~= "string" then
        return nil, "title 字段为必填项", "title", 40001
    end
    f_title = _M.strip_control_chars(f_title)
    local title_len = utf8_len(f_title)
    if title_len < 4 or title_len > 200 then
        return nil, "title 长度需在 4 至 200 字之间（当前 " .. title_len .. " 字）", "title", 40001
    end

    -- 4. content (必填, 10-5000 字)
    local f_content = raw["content"]
    if not f_content or type(f_content) ~= "string" then
        return nil, "content 字段为必填项", "content", 40001
    end
    f_content = _M.strip_control_chars(f_content)
    local content_len = utf8_len(f_content)
    if content_len < 10 or content_len > 5000 then
        return nil, "content 长度需在 10 至 5000 字之间（当前 " .. content_len .. " 字）", "content", 40001
    end

    -- 5. repro (选填, <= 2000 字)
    local f_repro = raw["repro"]
    if f_repro and type(f_repro) == "string" and f_repro ~= "" then
        f_repro = _M.strip_control_chars(f_repro)
        local repro_len = utf8_len(f_repro)
        if repro_len > 2000 then
            return nil, "repro 长度不能超过 2000 字", "repro", 40001
        end
    else
        f_repro = nil
    end

    -- 6. contact (选填, <= 100 字, 强制单行剥离换行防 Markdown 注入)
    local f_contact = raw["contact"]
    if f_contact and type(f_contact) == "string" and f_contact ~= "" then
        f_contact = _M.strip_control_chars(f_contact):gsub("[\r\n]+", " ")
        local contact_len = utf8_len(f_contact)
        if contact_len > 100 then
            return nil, "contact 长度不能超过 100 字", "contact", 40001
        end
    else
        f_contact = nil
    end

    -- 7. 敏感凭据检测 (title, content, repro, contact)
    if _M.check_sensitive(f_title) or _M.check_sensitive(f_content) or
       (f_repro and _M.check_sensitive(f_repro)) or
       (f_contact and _M.check_sensitive(f_contact)) then
        return nil, "内容包含疑似敏感密钥或凭据，已被安全拦截，请移除后重试", nil, 40002
    end

    -- 8. 防注入替换 (# -> ＃)
    f_title = _M.sanitize_hashes(f_title)
    f_content = _M.sanitize_hashes(f_content)
    if f_repro then f_repro = _M.sanitize_hashes(f_repro) end
    if f_contact then f_contact = _M.sanitize_hashes(f_contact) end

    -- 9. 元数据 (可选)
    local f_app_version = raw["appVersion"]
    if f_app_version and type(f_app_version) == "string" then
        f_app_version = _M.strip_control_chars(f_app_version):sub(1, 32)
    else
        f_app_version = nil
    end

    local f_version_code = raw["versionCode"]
    if f_version_code and type(f_version_code) == "number" and f_version_code >= 0 then
        f_version_code = math.floor(f_version_code)
    else
        f_version_code = nil
    end

    local f_android = raw["android"]
    if f_android and type(f_android) == "string" then
        f_android = _M.strip_control_chars(f_android):sub(1, 16)
    else
        f_android = nil
    end

    local f_device = raw["device"]
    if f_device and type(f_device) == "string" then
        f_device = _M.strip_control_chars(f_device):sub(1, 64)
    else
        f_device = nil
    end

    local f_tab = raw["tab"]
    if f_tab and type(f_tab) == "string" and VALID_TABS[f_tab] then
        -- valid
    else
        f_tab = "other"
    end

    local f_client_id = raw["clientId"]
    if f_client_id and type(f_client_id) == "string" then
        f_client_id = _M.strip_control_chars(f_client_id):sub(1, 36)
    else
        f_client_id = nil
    end

    local f_client_time = raw["clientTime"]
    if f_client_time and type(f_client_time) == "string" then
        f_client_time = _M.strip_control_chars(f_client_time):sub(1, 35)
    else
        f_client_time = os.date("!%Y-%m-%dT%H:%M:%SZ")
    end

    local f_client_sync_key = raw["clientSyncKey"]
    if f_client_sync_key and type(f_client_sync_key) == "string" then
        f_client_sync_key = _M.strip_control_chars(f_client_sync_key):sub(1, 128)
    else
        f_client_sync_key = nil
    end

    return {
        type = f_type,
        severity = f_severity,
        title = f_title,
        content = f_content,
        repro = f_repro,
        contact = f_contact,
        appVersion = f_app_version,
        versionCode = f_version_code,
        android = f_android,
        device = f_device,
        tab = f_tab,
        clientId = f_client_id,
        clientTime = f_client_time,
        clientSyncKey = f_client_sync_key
    }
end

return _M
