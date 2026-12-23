#!/usr/bin/env luajit
-- ==============================================================================
-- feedback-api/tests/test_parse.lua
-- 单元测试集：
-- 1. 标签判定与隔离 (W3)
-- 2. Markdown 写入与控制块生成 (W1/W2)
-- 3. 内容清洗、小标题保护与 client_sync_key 提取 (B1/W2/W4)
-- 4. 存量历史格式与 ** 兼容 (W2)
-- 5. 首行标签精确清洗规则，防止吞用户首行标题 (W5)
-- 6. Protobuf Varint 游标编解码与逐页拉取无洞验证 (B1)
-- ==============================================================================

-- 注入轻量 mock 以支持在独立 luajit 环境下免 OpenResty 运行
package.preload["cjson.safe"] = function()
    local cjson = {}
    local empty_sentinel = newproxy and newproxy(true) or setmetatable({}, { __jsontype = "array" })
    cjson.empty_array = empty_sentinel

    local function encode_val(v)
        if v == empty_sentinel then
            return "[]"
        elseif type(v) == "string" then
            return '"' .. v:gsub('\\', '\\\\'):gsub('"', '\\"'):gsub('\n', '\\n'):gsub('\r', '\\r'):gsub('\t', '\\t') .. '"'
        elseif type(v) == "table" then
            if #v > 0 then
                local arr = {}
                for i, item in ipairs(v) do
                    arr[i] = encode_val(item)
                end
                return "[" .. table.concat(arr, ",") .. "]"
            end
            local parts = {}
            for k, val in pairs(v) do
                table.insert(parts, '"' .. tostring(k) .. '":' .. encode_val(val))
            end
            return "{" .. table.concat(parts, ",") .. "}"
        end
        return tostring(v)
    end

    function cjson.encode(tbl)
        return encode_val(tbl)
    end
    function cjson.decode(str)
        if not str or str == "" then return nil end
        local res = {}
        for k, v in str:gmatch('"([%w_]+)"%s*:%s*"?([^",}]+)"?') do
            res[k] = tonumber(v) or v
        end
        return res
    end
    return cjson
end

package.preload["resty.http"] = function()
    local http = {}
    function http.new()
        return {
            set_timeout = function() end,
            request_uri = function() return { status = 200, body = "{}" } end
        }
    end
    return http
end

package.path = "./?.lua;./feedback-api/?.lua;./feedback-api/lib/?.lua;" .. package.path

local parse = require "feedback-api.lib.parse"
local memos = require "feedback-api.lib.memos"

local passed = 0
local failed = 0

local function assert_eq(desc, actual, expected)
    if actual == expected then
        passed = passed + 1
        print("  ✅ [PASS] " .. desc)
    else
        failed = failed + 1
        print("  ❌ [FAIL] " .. desc .. "\n     期望: " .. tostring(expected) .. "\n     实际: " .. tostring(actual))
    end
end

local function assert_true(desc, cond)
    if cond then
        passed = passed + 1
        print("  ✅ [PASS] " .. desc)
    else
        failed = failed + 1
        print("  ❌ [FAIL] " .. desc .. " (期望为 true)")
    end
end

print(">>> 开始执行 feedback-api 单元测试集...")

-- -----------------------------------------------------------------------------
-- 测试组 1: is_feedback_memo 标签隔离 (W3 修复验证)
-- -----------------------------------------------------------------------------
print("\n--- 1. is_feedback_memo 标签判定 ---")

assert_true("含 #反馈 标签判定为 feedback", parse.is_feedback_memo({ tags = { "反馈" } }))
assert_true("含 #工作 和 #反馈 标签判定为 feedback", parse.is_feedback_memo({ tags = { "工作", "反馈" } }))
assert_eq("纯 #工作 标签无控制块不得判定为 feedback (防泄露)", parse.is_feedback_memo({ tags = { "工作" }, content = "开会记录" }), false)
assert_true("纯 #工作 标签但含 <!-- feedback:v1 控制块兼容放行", parse.is_feedback_memo({
    tags = { "工作" },
    content = "历史反馈内容\n<!-- feedback:v1\n{}\n-->"
}))
assert_eq("纯 #工作 标签正文提及未闭合 feedback:v1 不得判为 feedback (问题 72 残余口)", parse.is_feedback_memo({
    tags = { "工作" },
    content = "今天排查 <!-- feedback:v1 解析规则记录，非公开反馈"
}), false)
assert_eq("其它无关标签判定为 false", parse.is_feedback_memo({ tags = { "生活", "随笔" } }), false)
assert_eq("nil 或空便签判定为 false", parse.is_feedback_memo(nil), false)

-- -----------------------------------------------------------------------------
-- 测试组 2: format_memo_content 生成规范 (W1 & W2 写入规范验证)
-- -----------------------------------------------------------------------------
print("\n--- 2. format_memo_content 格式化写入 ---")

local formatted = parse.format_memo_content({
    title = "待办同步超时",
    content = "离线队列提交待办时网络请求超时",
    type = "bug",
    severity = "high",
    tab = "todo",
    repro = "1. 断开 WiFi\n2. 点击新建待办",
    contact = "test@example.com",
    clientSyncKey = "sync_uuid_12345"
})

assert_true("格式化包含 #工作 #反馈 标签", formatted:find("#工作 #反馈") ~= nil)
assert_true("格式化包含 ## 标题", formatted:find("## 待办同步超时") ~= nil)
assert_true("格式化采用 ## 复现步骤 格式", formatted:find("## 复现步骤\n1. 断开 WiFi") ~= nil)
assert_true("格式化采用 ## 联系方式 格式", formatted:find("## 联系方式\ntest@example.com") ~= nil)
assert_true("格式化控制块注入 clientSyncKey", formatted:find("syncKey") ~= nil and formatted:find("sync_uuid_12345") ~= nil)
assert_true("格式化包含跨行控制块 <!-- feedback:v1", formatted:find("<!%-%- feedback:v1") ~= nil)

-- -----------------------------------------------------------------------------
-- 测试组 3: parse_memo 内容清洗与小标题保留 (B1 & W2 核心阻断项回归)
-- -----------------------------------------------------------------------------
print("\n--- 3. parse_memo 解析与内容清洗 (B1 / W2 回归) ---")

local sample_new = {
    name = "memos/101",
    createTime = "2026-11-09T10:00:00Z",
    updateTime = "2026-11-09T10:05:00Z",
    tags = { "反馈" },
    content = [[#工作 #反馈

## 离线提交闪退排查
这是反馈正文的第一段描述。

## 详细异常堆栈
java.lang.NullPointerException at Example.kt:42

## 复现步骤
1. 打开应用
2. 连击两次同步

## 联系方式
tg: @liukoushui

<!-- feedback:v1
{"type":"bug","severity":"high","tab":"todo","syncKey":"key_999"}
-->]]
}

local item_new = parse.parse_memo(sample_new)
assert_eq("提取标题正确", item_new.title, "离线提交闪退排查")
assert_true("content 彻底剔除控制块 (不含 <!--)", item_new.content:find("<!%-%-") == nil)
assert_true("content 保留用户内部二级标题 ## 详细异常堆栈", item_new.content:find("## 详细异常堆栈") ~= nil)
assert_true("content 包含正文第一段", item_new.content:find("这是反馈正文的第一段描述。") ~= nil)
assert_true("content 剔除复现步骤正文，避免重复", item_new.content:find("连击两次同步") == nil)
assert_true("content 剔除联系方式正文，避免重复", item_new.content:find("tg: @liukoushui") == nil)
assert_true("结构化提取 repro 成功", item_new.repro:find("连击两次同步") ~= nil)
assert_eq("结构化提取 contact 成功", item_new.contact, "tg: @liukoushui")
assert_eq("提取 client_sync_key 成功", item_new.client_sync_key, "key_999")

-- -----------------------------------------------------------------------------
-- 测试组 4: 兼容线上历史格式与 **复现步骤**： 行 (W2 兼容性验证)
-- -----------------------------------------------------------------------------
print("\n--- 4. parse_memo 存量格式与 ** 兼容解析 ---")

local sample_legacy = {
    name = "memos/99",
    createTime = "2026-11-08T12:00:00Z",
    updateTime = "2026-11-08T12:00:00Z",
    tags = { "工作", "反馈" },
    content = [[#工作 #反馈

## 历史遗留格式便签
正文第一行描述内容。

## 用户的小标题
正文第二行。

**复现步骤**：旧版单行复现步骤文本

**联系方式**：user_legacy@test.com

<!-- feedback:v1
{"type":"feature","severity":"medium","tab":"memos"}
-->]]
}

local item_legacy = parse.parse_memo(sample_legacy)
assert_eq("提取旧版标题正确", item_legacy.title, "历史遗留格式便签")
assert_true("旧版 content 彻底剔除控制块", item_legacy.content:find("<!%-%-") == nil)
assert_true("旧版 content 保留用户小标题", item_legacy.content:find("## 用户的小标题") ~= nil)
assert_true("旧版 content 剔除旧格式复现步骤文本", item_legacy.content:find("旧版单行复现步骤文本") == nil)
assert_true("旧版 content 剔除旧格式联系方式文本", item_legacy.content:find("user_legacy@test.com") == nil)
assert_eq("旧版结构化提取 repro 成功", item_legacy.repro, "旧版单行复现步骤文本")
assert_eq("旧版结构化提取 contact 成功", item_legacy.contact, "user_legacy@test.com")

-- -----------------------------------------------------------------------------
-- 测试组 5: 首行标签精确清洗规则，防止吞用户首行 (W5 修复验证)
-- -----------------------------------------------------------------------------
print("\n--- 5. strip_leading_tag_line 保护正文首行 (W5 验证) ---")

local text_with_tags = "#工作 #反馈\n正文描述内容"
assert_eq("已知标签行成功剥离", parse.strip_leading_tag_line(text_with_tags), "正文描述内容")

local text_single_tag = "#工作\n正文描述内容"
assert_eq("单已知标签行剥离", parse.strip_leading_tag_line(text_single_tag), "正文描述内容")

local text_h1 = "# 用户的一级标题\n正文描述内容"
assert_eq("用户 # 一级标题严禁误删", parse.strip_leading_tag_line(text_h1), text_h1)

local text_h2 = "## 用户小标题开头\n正文描述内容"
assert_eq("正文以 ## 小标题开头严禁误删", parse.strip_leading_tag_line(text_h2), text_h2)

local text_unknown_tag = "#日常随笔\n今天天气真好"
assert_eq("未知标签行严禁误删", parse.strip_leading_tag_line(text_unknown_tag), text_unknown_tag)

local sample_no_tags = {
    name = "memos/105",
    createTime = "2026-11-09T10:00:00Z",
    updateTime = "2026-11-09T10:00:00Z",
    tags = { "反馈" },
    content = [[# 这是用户的第一级标题
正文内容第一行。
## 小节
正文内容第二行。]]
}
local item_no_tags = parse.parse_memo(sample_no_tags)
assert_true("无标签行时正文首行完整保留", item_no_tags.content:find("正文内容第一行。") ~= nil)
assert_true("无标签行时正文小节完整保留", item_no_tags.content:find("## 小节") ~= nil)

local sample_desc_subheading = {
    name = "memos/106",
    createTime = "2026-12-06T10:00:00Z",
    updateTime = "2026-12-06T10:00:00Z",
    tags = { "反馈" },
    content = [[#工作 #反馈
## 标题
问题83回归标题
## 描述
## 我的小标题
正文段落一
正文段落二]]
}
local item_desc_sub = parse.parse_memo(sample_desc_subheading)
assert_eq("旧版 ## 描述 内首行 ## 小标题完整保留 (Issue 83)", item_desc_sub.content, "## 我的小标题\n正文段落一\n正文段落二")

local sample_desc_h4 = {
    name = "memos/107",
    createTime = "2026-12-06T10:00:00Z",
    updateTime = "2026-12-06T10:00:00Z",
    tags = { "反馈" },
    content = [[## 标题
深层标题测试
## 描述
#### 深层标题
正文]]
}
local item_desc_h4 = parse.parse_memo(sample_desc_h4)
assert_eq("旧版 ## 描述 内 #### 深层标题完整保留 (Issue 83)", item_desc_h4.content, "#### 深层标题\n正文")

local sample_no_desc_h4 = {
    name = "memos/108",
    createTime = "2026-12-06T10:00:00Z",
    updateTime = "2026-12-06T10:00:00Z",
    tags = { "反馈" },
    content = [[#反馈
#### 深层标题
正文]]
}
local item_no_desc_h4 = parse.parse_memo(sample_no_desc_h4)
assert_eq("无 ## 描述 段时首行 #### 深层标题不被 ## 前缀误剥 (Issue 83)", item_no_desc_h4.content, "#### 深层标题\n正文")

-- -----------------------------------------------------------------------------
-- 测试组 6: Protobuf Varint 游标编解码与分页无洞验证 (B1 修复验证)
-- -----------------------------------------------------------------------------
print("\n--- 6. Protobuf 游标编解码与分页完整性 (B1 核心验证) ---")

local tok5 = memos.encode_token(5, 5)
assert_eq("编码 offset=5, limit=5 为 CAUQBQ==", tok5, "CAUQBQ==")
assert_eq("解码 CAUQBQ== 为 offset 5", memos.decode_token("CAUQBQ=="), 5)

local tok300 = memos.encode_token(300, 50)
assert_eq("解码 offset=300 正确", memos.decode_token(tok300), 300)
assert_eq("空游标解码为 0", memos.decode_token(""), 0)
assert_eq("nil 游标解码为 0", memos.decode_token(nil), 0)

-- 模拟全量数据集中包含 34 条 memo，其中 10 条为反馈 memo
local mock_db = {}
for i = 1, 34 do
    local is_fb = (i % 3 == 1) -- 1, 4, 7, 10, 13, 16, 19, 22, 25, 28 (共 10 条)
    table.insert(mock_db, {
        name = "memos/" .. i,
        id = i,
        createTime = "2026-11-09T10:00:00Z",
        updateTime = "2026-11-09T10:00:00Z",
        tags = is_fb and { "反馈" } or { "日常" },
        content = is_fb and ("#反馈\n## 标题 " .. i .. "\n正文 " .. i) or ("日常记录 " .. i)
    })
end

-- 验证模拟驱动：用 limit=5 从首页跟随游标翻页直到结束
local collected_ids = {}
local cur = nil
local page_count = 0

while true do
    page_count = page_count + 1
    local offset = memos.decode_token(cur)
    local page_items = {}
    local fetch_size = 20
    local page_memos = {}
    for idx = offset + 1, math.min(offset + fetch_size, #mock_db) do
        table.insert(page_memos, mock_db[idx])
    end

    local consumed_in_page = 0
    local interrupted = false
    for idx, m in ipairs(page_memos) do
        consumed_in_page = idx
        if parse.is_feedback_memo(m) then
            local item = parse.parse_memo(m)
            table.insert(page_items, item)
            table.insert(collected_ids, item.id)
            if #page_items >= 5 then
                interrupted = true
                break
            end
        end
    end

    local is_upstream_end = (offset + #page_memos >= #mock_db)
    if interrupted then
        if is_upstream_end and consumed_in_page >= #page_memos then
            cur = nil
        else
            cur = memos.encode_token(offset + consumed_in_page, 5)
        end
    elseif is_upstream_end then
        cur = nil
    else
        cur = memos.encode_token(offset + #page_memos, 5)
    end

    if not cur or page_count > 20 then
        break
    end
end

assert_eq("逐页爬取收集到全部 12 条反馈 (零丢失)", #collected_ids, 12)
local expected_ids = { "memos/1", "memos/4", "memos/7", "memos/10", "memos/13", "memos/16", "memos/19", "memos/22", "memos/25", "memos/28", "memos/31", "memos/34" }
for idx, exp_id in ipairs(expected_ids) do
    assert_eq("第 " .. idx .. " 条反馈 ID 一致", collected_ids[idx], exp_id)
end

-- -----------------------------------------------------------------------------
-- 测试组 7: api.lua 真实执行回归 — 空结果 userdata 哨兵契约与 limit=100 对齐 (B1 / N1)
-- -----------------------------------------------------------------------------
print("\n--- 7. api.lua GET 空态响应 (userdata 哨兵) 与 limit 上限回归 ---")

local cjson_mock = require "cjson.safe"
assert_true("cjson.empty_array 在测试环境中为 userdata 哨兵", (newproxy == nil) or type(cjson_mock.empty_array) == "userdata")

local captured = {}
local requested_fetch_sizes = {}
local saved_ngx = _G.ngx
local saved_loaded = {}
for _, mod in ipairs({ "json", "validate", "memos", "parse" }) do
    saved_loaded[mod] = package.loaded[mod]
end

local json_mod = require "feedback-api.lib.json"
local validate_mod = require "feedback-api.lib.validate"
local parse_mod = require "feedback-api.lib.parse"
package.loaded["json"] = json_mod
package.loaded["validate"] = validate_mod
package.loaded["parse"] = parse_mod
package.loaded["memos"] = {
    decode_token = memos.decode_token,
    encode_token = memos.encode_token,
    list_memos = function(page_size, page_token)
        table.insert(requested_fetch_sizes, page_size)
        return {
            memos = {
                { name = "memos/901", tags = { "日常" }, content = "纯日常便签" }
            },
            nextPageToken = ""
        }
    end
}

local exit_sentinel = {}
_G.ngx = {
    header = {},
    var = { remote_addr = "127.0.0.1" },
    shared = { feedback_cache = nil },
    re = {
        find = function(s, pat)
            return s:find(pat)
        end
    },
    status = 0,
    now = function() return 1000.0 end,
    md5 = function(s) return "deadbeef" end,
    say = function(body) captured.body = body end,
    exit = function(code)
        captured.status = _G.ngx.status
        error(exit_sentinel)
    end,
    req = {
        get_method = function() return "GET" end,
        get_uri_args = function() return { limit = "200" } end,
        get_headers = function() return {} end
    }
}

print("\n--- 8. validate.lua 校验与 truncated varint 防崩回归 ---")
local validated_ok, v_err = validate_mod.validate_post_request({
    type = "bug",
    severity = "high",
    title = "测试提交反馈报错回归",
    content = "校验 validate.lua 中 clientSyncKey 与合法输入不会崩溃",
    clientSyncKey = "sync-key-123"
})
assert_true("validate_post_request 对合法请求返回 cleaned 表 (fix body.clientSyncKey)", validated_ok ~= nil and v_err == nil)
assert_eq("validate_post_request 保留 clientSyncKey", validated_ok and validated_ok.clientSyncKey, "sync-key-123")

assert_true("memos.decode_token 遇到截断 varint 不崩溃", memos.decode_token("CA==") >= 0 and memos.decode_token("CMg=") >= 0)

local ok, err = pcall(dofile, "feedback-api/api.lua")
assert_true("api.lua 空结果在 userdata 哨兵下未崩溃而是正常 ngx.exit", (not ok and err == exit_sentinel))
assert_eq("api.lua 空结果 HTTP 状态码为 200", captured.status, 200)
assert_true("api.lua 空结果 JSON 严格包含 \"items\":[]", captured.body and captured.body:find('"items":%[%]') ~= nil)
assert_true("api.lua 空结果 JSON 严格包含 \"count\":0", captured.body and captured.body:find('"count":0') ~= nil)
assert_eq("api.lua GET limit=200 已对齐截断至 fetch_size<=100", requested_fetch_sizes[1], 100)

-- POST 端到端冒烟验证（确保 validate.validate_post_request -> memos.create_memo 链路正常）
local post_created_content = nil
package.loaded["memos"].create_memo = function(content)
    post_created_content = content
    return { name = "memos/fb-999", createTime = "2026-12-02T07:00:00Z" }
end
captured = {}
_G.ngx.status = 0
_G.ngx.header = {}
_G.ngx.req = {
    get_method = function() return "POST" end,
    read_body = function() end,
    get_body_data = function()
        return '{"type":"bug","severity":"high","title":"POST端到端测试标题","content":"验证提交反馈不再因全局 body 为 nil 触发 500","clientSyncKey":"sync-e2e-1"}'
    end,
    get_headers = function() return {} end
}
local post_ok, post_err = pcall(dofile, "feedback-api/api.lua")
assert_true("api.lua POST 请求正常 ngx.exit", (not post_ok and post_err == exit_sentinel))
assert_eq("api.lua POST 返回 200", captured.status, 200)
assert_true("api.lua POST 成功注入 clientSyncKey 到 memo 正文", post_created_content and post_created_content:find("sync-e2e-1", 1, true) ~= nil)

_G.ngx = saved_ngx
for _, mod in ipairs({ "json", "validate", "memos", "parse" }) do
    package.loaded[mod] = saved_loaded[mod]
end

print(string.format("\n=================================================="))
print(string.format("测试汇总: 通过 %d 项, 失败 %d 项", passed, failed))
print(string.format("=================================================="))

if failed > 0 then
    os.exit(1)
else
    os.exit(0)
end
