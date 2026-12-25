local cjson = require "cjson.safe"

local _M = {}

local function neutralize_comment_markers(s)
    if type(s) ~= "string" then return "" end
    return (s:gsub("<!%-%-", "＜!--"):gsub("%-%->", "--＞"))
end

-- Format memo content when creating (简洁微提醒格式，避免前端显示大段元数据冗余)
function _M.format_memo_content(data)
    local meta = {
        id = data.clientId or "",
        type = data.type,
        severity = data.severity or "medium",
        tab = data.tab or "other",
        version = data.appVersion or "",
        code = data.versionCode or 0,
        android = data.android or "",
        device = data.device or "",
        syncKey = data.clientSyncKey or ""
    }
    local meta_json = cjson.encode(meta)

    local lines = {
        "#工作 #反馈",
        "",
        "## " .. neutralize_comment_markers(data.title or "用户反馈"),
        neutralize_comment_markers(data.content or ""),
    }

    if data.repro and data.repro ~= "" and data.repro ~= "（无）" and data.repro ~= "(无)" then
        table.insert(lines, "")
        table.insert(lines, "## 复现步骤")
        table.insert(lines, neutralize_comment_markers(data.repro))
    end

    if data.contact and data.contact ~= "" and data.contact ~= "（未填写）" and data.contact ~= "(未填写)" then
        table.insert(lines, "")
        table.insert(lines, "## 联系方式")
        table.insert(lines, neutralize_comment_markers(data.contact))
    end

    table.insert(lines, "")
    table.insert(lines, "<!-- feedback:v1")
    table.insert(lines, meta_json)
    table.insert(lines, "-->")

    return table.concat(lines, "\n")
end

-- Parse status from tags according to Section 6.2 priority:
-- #已解决 > #不修复 > #重复 > #处理中 > open
local function resolve_status(tags)
    if not tags or type(tags) ~= "table" then return "open" end
    local tag_map = {}
    for _, t in ipairs(tags) do
        tag_map[t] = true
    end
    if tag_map["已解决"] then return "resolved" end
    if tag_map["不修复"] then return "wontfix" end
    if tag_map["重复"] then return "duplicate" end
    if tag_map["处理中"] then return "in_progress" end
    return "open"
end

-- Check if memo is feedback or work memo
function _M.is_feedback_memo(memo)
    if not memo or not memo.tags or type(memo.tags) ~= "table" then
        return false
    end
    local has_feedback = false
    local has_work = false
    for _, t in ipairs(memo.tags) do
        if t == "反馈" then
            has_feedback = true
        elseif t == "工作" then
            has_work = true
        end
    end
    -- 首要判据：带 #反馈 标签
    if has_feedback then
        return true
    end
    -- 兼容历史：仅含 #工作 时，需结合完整的 <!-- feedback:v1 ... --> 控制块二次确认，防止正文提及字面字符串泄露 (问题 72)
    if has_work and memo.content and memo.content:find("<!%-%-%s*feedback:v1[%s%S]-%-%->") then
        return true
    end
    return false
end

local KNOWN_FEEDBACK_TAGS = {
    ["工作"] = true,
    ["反馈"] = true,
    ["已解决"] = true,
    ["不修复"] = true,
    ["重复"] = true,
    ["处理中"] = true,
}

local function strip_leading_tag_line(str)
    local first_line, rest = str:match("^%s*([^\r\n]+)\r?\n?(.*)$")
    if not first_line then return str end
    local has_tag = false
    local only_known_tags = true
    for word in first_line:gmatch("%S+") do
        local tag_name = word:match("^#([^%s#]+)$")
        if tag_name and KNOWN_FEEDBACK_TAGS[tag_name] then
            has_tag = true
        else
            only_known_tags = false
            break
        end
    end
    if has_tag and only_known_tags then
        return rest
    end
    return str
end
_M.strip_leading_tag_line = strip_leading_tag_line

-- Parse a single memo object returned by Memos API into FeedbackItem
function _M.parse_memo(memo)
    local raw_content = memo.content or ""
    local tags = memo.tags or {}
    local status = resolve_status(tags)

    -- Extract control block <!-- feedback:v1 ... --> (cross-line safe)
    local meta = nil
    local json_str = raw_content:match("<!%-%-%s*feedback:v1%s*([%s%S]-)%s*%-%->")
    if json_str then
        meta = cjson.decode(json_str)
    end
    if type(meta) ~= "table" then
        meta = {}
    end

    -- Title extraction (兼容历史 ## 标题 与新版 ## <title>)
    local title = raw_content:match("## 标题\n(.-)\n")
    if not title or title == "" then
        title = raw_content:match("##%s*([^\n]+)")
    end
    if not title or title == "" then
        -- Fallback: first non-empty line without # tags
        for line in raw_content:gmatch("[^\r\n]+") do
            local trimmed = line:gsub("^%s*(.-)%s*$", "%1")
            if trimmed ~= "" and not trimmed:match("^#[^%s]+") and not trimmed:match("^%*%*") and not trimmed:match("^<!%-%-") then
                title = trimmed:sub(1, 80)
                break
            end
        end
    end
    if not title or title == "" then
        title = "(无标题)"
    else
        title = title:gsub("^%s*(.-)%s*$", "%1")
    end

    -- Repro extraction (兼容新版 ## 复现步骤 与存量 **复现步骤**：)
    local repro = raw_content:match("## 复现步骤\n([%s%S]-)\n##")
    if not repro or repro == "" then
        repro = raw_content:match("## 复现步骤\n([%s%S]-)\n<!%-%-")
    end
    if not repro or repro == "" then
        repro = raw_content:match("## 复现步骤\n([%s%S]-)$")
    end
    if not repro or repro == "" then
        repro = raw_content:match("%*%*复现步骤%*%*：%s*([^\r\n]+)")
    end
    if repro then
        repro = repro:gsub("^%s*(.-)%s*$", "%1")
        if repro == "（无）" or repro == "(无)" or repro == "" then
            repro = nil
        end
    end

    -- Contact extraction (兼容新版 ## 联系方式 与存量 **联系方式**：)
    local contact = raw_content:match("## 联系方式\n([%s%S]-)\n##")
    if not contact or contact == "" then
        contact = raw_content:match("## 联系方式\n([%s%S]-)\n<!%-%-")
    end
    if not contact or contact == "" then
        contact = raw_content:match("## 联系方式\n([%s%S]-)$")
    end
    if not contact or contact == "" then
        contact = raw_content:match("%*%*联系方式%*%*：%s*([^\r\n]+)")
    end
    if contact then
        contact = contact:gsub("^%s*(.-)%s*$", "%1")
        if contact == "（未填写）" or contact == "(未填写)" or contact == "" then
            contact = nil
        end
    end

    -- Content extraction and sanitization
    -- [仅兼容历史格式] 历史旧版 memo 存在 ## 描述 小标题，新版直接作为首段正文
    local used_legacy_desc_section = false
    local content = raw_content:match("## 描述\n([%s%S]-)\n##")
    if not content or content == "" then
        content = raw_content:match("## 描述\n([%s%S]-)\n<!%-%-")
    end
    if not content or content == "" then
        content = raw_content:match("## 描述\n([%s%S]-)$")
    end
    if content and content ~= "" then
        used_legacy_desc_section = true
    else
        content = raw_content
    end

    -- 1. Strip <!-- feedback:v1 ... --> control comments completely (cross-line safe)
    content = content:gsub("<!%-%-%s*feedback:v1[%s%S]-%-%->", "")

    -- 2. Strip repro and contact blocks if present in content
    content = content:gsub("## 复现步骤\n[%s%S]-(\n##)", "%1")
    content = content:gsub("## 复现步骤\n[%s%S]-$", "")
    content = content:gsub("%*%*复现步骤%*%*：[^\r\n]*\r?\n?", "")

    content = content:gsub("## 联系方式\n[%s%S]-(\n##)", "%1")
    content = content:gsub("## 联系方式\n[%s%S]-$", "")
    content = content:gsub("%*%*联系方式%*%*：[^\r\n]*\r?\n?", "")

    -- 3. 严格清洗且仅剥离由已知标签组成的顶层首行 (W5 修复：保护正文一级标题 # 与二级小标题 ##)
    content = strip_leading_tag_line(content)

    -- 4. 仅当非 ## 描述 段提取且首行确为与主标题一致的 ## <title> 标题行时才剥离，严禁误删用户二级/多级小标题 (问题 83)
    if not used_legacy_desc_section then
        local first_heading = content:match("^%s*##%s+([^\r\n]+)")
        if first_heading then
            local normalized_heading = first_heading:gsub("^%s*(.-)%s*$", "%1")
            if normalized_heading == title then
                content = content:gsub("^%s*##%s+[^\r\n]+\r?\n?", "", 1)
            end
        end
    end

    -- 5. Trim leading and trailing whitespaces
    content = content:gsub("^%s*(.-)%s*$", "%1")

    -- Meta fallbacks from markdown if control block missing
    local m_type = meta.type
    if not m_type or m_type == "" then
        m_type = raw_content:match("%*%*类型%*%*：%s*(%a+)") or "other"
    end

    local m_severity = meta.severity
    if not m_severity or m_severity == "" then
        m_severity = raw_content:match("%*%*级别%*%*：%s*(%a+)") or "medium"
    end

    local m_tab = meta.tab
    if not m_tab or m_tab == "" then
        m_tab = raw_content:match("%*%*入口%*%*：%s*(%a+)") or "other"
    end

    local m_version = meta.version
    if not m_version or m_version == "" then
        m_version = raw_content:match("%*%*版本%*%*：%s*([%w%.-]+)")
    end

    local m_code = meta.code
    if not m_code then
        local c_str = raw_content:match("%*%*版本%*%*：.-%((%d+)%)")
        if c_str then m_code = tonumber(c_str) end
    end

    local m_android = meta.android
    if not m_android or m_android == "" then
        m_android = raw_content:match("%*%*系统%*%*：Android%s*([%w%.-]+)")
    end

    local m_device = meta.device
    if not m_device or m_device == "" then
        m_device = raw_content:match("%*%*机型%*%*：%s*([^\r\n｜|]+)")
        if m_device then m_device = m_device:gsub("^%s*(.-)%s*$", "%1") end
    end

    local memo_name = (type(memo.name) == "string") and memo.name or ""
    local short_id = memo_name:match("memos/(.+)") or memo_name
    local url = "https://memos.example.com/m/" .. short_id

    return {
        id = memo.name,
        created_at = memo.createTime,
        updated_at = memo.updateTime,
        type = m_type,
        severity = m_severity,
        title = title,
        content = content,
        repro = repro,
        contact = contact,
        app_version = m_version,
        version_code = m_code,
        android = m_android,
        device = m_device,
        tab = m_tab,
        status = status,
        tags = tags,
        url = url,
        client_sync_key = (meta.syncKey and meta.syncKey ~= "") and meta.syncKey or nil
    }
end

return _M
