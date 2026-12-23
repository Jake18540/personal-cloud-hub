#!/usr/bin/env luajit
-- ==============================================================================
-- notice-admin/tests/test_api.lua
-- Directly loads notice-admin/api.lua under mocked ngx/io/os/cjson.safe to test:
-- 1. W11: cjson.empty_array used on GET fallback & DELETE (no "notices":{} bug)
-- 2. W10: f:write, f:close, and os.rename failures return HTTP 500 & never clobber
-- 3. Issue 98/101: POST preserves unrelated notices (merge), fail-closes on corrupt
--    existing JSON unless replace=true, generates collision-free deterministic IDs,
--    and cleans up unique per-request temp files.
-- ==============================================================================

-- 1. Full recursive JSON codec matching lua-cjson object vs empty_array semantics
local empty_sentinel = newproxy and newproxy(true) or setmetatable({}, { __jsontype = "array" })
local json_null = newproxy and newproxy(true) or setmetatable({}, { __jsontype = "null" })

local function json_escape(s)
    return s:gsub('\\', '\\\\')
        :gsub('"', '\\"')
        :gsub('\n', '\\n')
        :gsub('\r', '\\r')
        :gsub('\t', '\\t')
end

local function is_array(t)
    local n = #t
    local count = 0
    for k, _ in pairs(t) do
        if type(k) ~= "number" or k < 1 or k > n or math.floor(k) ~= k then
            return false
        end
        count = count + 1
    end
    return count > 0 and count == n
end

local function encode_val(v)
    if v == empty_sentinel then
        return "[]"
    elseif v == json_null then
        return "null"
    elseif type(v) == "string" then
        return '"' .. json_escape(v) .. '"'
    elseif type(v) == "number" or type(v) == "boolean" then
        return tostring(v)
    elseif type(v) == "table" then
        -- Empty Lua table {} encodes as "{}" just like real lua-cjson!
        if is_array(v) then
            local arr = {}
            for i = 1, #v do
                arr[i] = encode_val(v[i])
            end
            return "[" .. table.concat(arr, ",") .. "]"
        end
        local keys = {}
        for k, val in pairs(v) do
            if val ~= nil then
                table.insert(keys, tostring(k))
            end
        end
        table.sort(keys)
        local parts = {}
        for _, k in ipairs(keys) do
            table.insert(parts, '"' .. json_escape(k) .. '":' .. encode_val(v[k]))
        end
        return "{" .. table.concat(parts, ",") .. "}"
    end
    return "null"
end

local function decode_json(str)
    if type(str) ~= "string" then return nil, "not a string" end
    local pos = 1
    local len = #str

    local function skip_ws()
        while pos <= len do
            local c = str:sub(pos, pos)
            if c == " " or c == "\t" or c == "\n" or c == "\r" then
                pos = pos + 1
            else
                break
            end
        end
    end

    local parse_value

    local function parse_string()
        if str:sub(pos, pos) ~= '"' then return nil, "expected quote" end
        pos = pos + 1
        local out = {}
        while pos <= len do
            local c = str:sub(pos, pos)
            if c == '"' then
                pos = pos + 1
                return table.concat(out)
            elseif c == "\\" then
                pos = pos + 1
                local esc = str:sub(pos, pos)
                if esc == '"' or esc == "\\" or esc == "/" then
                    table.insert(out, esc)
                elseif esc == "n" then
                    table.insert(out, "\n")
                elseif esc == "r" then
                    table.insert(out, "\r")
                elseif esc == "t" then
                    table.insert(out, "\t")
                else
                    table.insert(out, esc)
                end
                pos = pos + 1
            else
                table.insert(out, c)
                pos = pos + 1
            end
        end
        return nil, "unterminated string"
    end

    local function parse_number()
        local s = str:match("^-?%d+%.?%d*[eE]?[+-]?%d*", pos)
        if not s or s == "" or s == "-" then return nil, "invalid number" end
        pos = pos + #s
        return tonumber(s)
    end

    local function parse_array()
        pos = pos + 1 -- skip '['
        local arr = {}
        skip_ws()
        if str:sub(pos, pos) == "]" then
            pos = pos + 1
            return arr
        end
        while pos <= len do
            local val, err = parse_value()
            if err then return nil, err end
            table.insert(arr, val)
            skip_ws()
            local sep = str:sub(pos, pos)
            if sep == "]" then
                pos = pos + 1
                return arr
            elseif sep == "," then
                pos = pos + 1
            else
                return nil, "expected , or ] in array"
            end
        end
        return nil, "unterminated array"
    end

    local function parse_object()
        pos = pos + 1 -- skip '{'
        local obj = {}
        skip_ws()
        if str:sub(pos, pos) == "}" then
            pos = pos + 1
            return obj
        end
        while pos <= len do
            skip_ws()
            local key, kerr = parse_string()
            if kerr then return nil, kerr end
            skip_ws()
            if str:sub(pos, pos) ~= ":" then return nil, "expected :" end
            pos = pos + 1
            local val, verr = parse_value()
            if verr then return nil, verr end
            obj[key] = val
            skip_ws()
            local sep = str:sub(pos, pos)
            if sep == "}" then
                pos = pos + 1
                return obj
            elseif sep == "," then
                pos = pos + 1
            else
                return nil, "expected , or } in object"
            end
        end
        return nil, "unterminated object"
    end

    parse_value = function()
        skip_ws()
        if pos > len then return nil, "unexpected eof" end
        local c = str:sub(pos, pos)
        if c == '"' then
            return parse_string()
        elseif c == "{" then
            return parse_object()
        elseif c == "[" then
            return parse_array()
        elseif str:sub(pos, pos + 3) == "true" then
            pos = pos + 4
            return true
        elseif str:sub(pos, pos + 4) == "false" then
            pos = pos + 5
            return false
        elseif str:sub(pos, pos + 3) == "null" then
            pos = pos + 4
            return json_null
        else
            return parse_number()
        end
    end

    local val, err = parse_value()
    if err then return nil, err end
    skip_ws()
    if pos <= len then return nil, "trailing garbage" end
    return val
end

package.preload["cjson.safe"] = function()
    return {
        empty_array = empty_sentinel,
        null = json_null,
        encode = function(v) return encode_val(v) end,
        decode = function(s) return decode_json(s) end
    }
end

local cjson = require("cjson.safe")

-- 2. Virtual filesystem + fault injection hooks around io/os/ngx
local NOTICE_PATH = "/usr/share/nginx/html/app/notice.json"
local SECRET_PATH = "/www/conf.d/secrets/notice_admin.key"
local BODY_TMP_PREFIX = "/tmp/ngx_client_body_"

local vfs = {}
local faults = {
    fail_write = nil,
    fail_close = nil,
    fail_rename = nil,
    fail_read_notice = nil
}
local seen_tmp_paths = {}

local orig_io_open = io.open
local orig_os_rename = os.rename
local orig_os_remove = os.remove
local orig_os_time = os.time

local function reset_env()
    vfs = {
        [SECRET_PATH] = "super-secret-token\n"
    }
    faults.fail_write = nil
    faults.fail_close = nil
    faults.fail_rename = nil
    faults.fail_read_notice = nil
    seen_tmp_paths = {}
end

local function is_virtual_path(path)
    local p = tostring(path)
    return p == NOTICE_PATH or p == SECRET_PATH or p:find(NOTICE_PATH .. ".tmp.", 1, true) == 1 or p:find(BODY_TMP_PREFIX, 1, true) == 1
end

io.open = function(path, mode)
    if not is_virtual_path(path) then
        return orig_io_open(path, mode)
    end
    mode = mode or "r"
    if mode:sub(1, 1) == "r" then
        if path == NOTICE_PATH and faults.fail_read_notice then
            return nil, faults.fail_read_notice
        end
        local content = vfs[path]
        if not content then
            return nil, path .. ": No such file or directory"
        end
        local closed = false
        return {
            read = function(_, fmt)
                if fmt == "*l" then
                    return content:match("^([^\r\n]*)")
                end
                return content
            end,
            close = function()
                closed = true
                return true
            end
        }
    elseif mode:sub(1, 1) == "w" then
        if tostring(path):find(".tmp.", 1, true) then
            table.insert(seen_tmp_paths, path)
        end
        local buf = {}
        return {
            write = function(_, data)
                if faults.fail_write then
                    return nil, faults.fail_write
                end
                table.insert(buf, tostring(data))
                return true
            end,
            close = function()
                if faults.fail_close then
                    return nil, faults.fail_close
                end
                vfs[path] = table.concat(buf)
                return true
            end
        }
    end
    return nil, "unsupported mode"
end

os.rename = function(src, dst)
    if not (is_virtual_path(src) or is_virtual_path(dst)) then
        return orig_os_rename(src, dst)
    end
    if faults.fail_rename then
        return nil, faults.fail_rename
    end
    if not vfs[src] then
        return nil, "No such file or directory"
    end
    vfs[dst] = vfs[src]
    vfs[src] = nil
    return true
end

os.remove = function(path)
    if not is_virtual_path(path) then
        return orig_os_remove(path)
    end
    vfs[path] = nil
    return true
end

os.time = function()
    return 1763210000
end

local function count_tmp_files()
    local cnt = 0
    for k, _ in pairs(vfs) do
        if tostring(k):find(".tmp.", 1, true) then
            cnt = cnt + 1
        end
    end
    return cnt
end

local function run_request(opts)
    local out = {}
    local exit_sentinel = { __ngx_exit = true }
    local status_code = 200
    _G.ngx = {
        status = 200,
        header = {},
        worker = { pid = function() return opts.pid or 4242 end },
        now = function() return opts.now or 1763210000.125 end,
        req = {
            get_method = function() return opts.method or "GET" end,
            get_headers = function() return opts.headers or {} end,
            get_uri_args = function() return opts.uri_args or {} end,
            read_body = function() end,
            get_body_data = function() return opts.body end,
            get_body_file = function() return opts.body_file end
        },
        say = function(s) table.insert(out, tostring(s)) end,
        exit = function(code)
            status_code = code
            error(exit_sentinel)
        end
    }

    local chunk, load_err = loadfile("notice-admin/api.lua")
    assert(chunk, "failed to load notice-admin/api.lua: " .. tostring(load_err))

    local ok, err = pcall(chunk)
    if not ok and err ~= exit_sentinel then
        error("unexpected runtime error in api.lua: " .. tostring(err))
    end

    local raw_body = table.concat(out)
    local parsed = decode_json(raw_body)
    return _G.ngx.status ~= 200 and _G.ngx.status or status_code, raw_body, parsed
end

-- ==============================================================================
-- Test Suite
-- ==============================================================================
local passed = 0
local function test(name, fn)
    reset_env()
    fn()
    passed = passed + 1
    print(string.format("[PASS] %s", name))
end

test("1. GET missing file returns JSON array notices:[] (W11)", function()
    local status, raw, parsed = run_request({ method = "GET" })
    assert(status == 200, "expected 200, got " .. tostring(status))
    assert(raw:find('"notices":[]', 1, true), "expected literal notices:[], got: " .. raw)
    assert(parsed and parsed.code == 0 and type(parsed.data.notices) == "table" and #parsed.data.notices == 0)
end)

test("2. DELETE writes literal notices:[] JSON array, not notices:{} (W11)", function()
    vfs[NOTICE_PATH] = '{"version":2,"notices":[{"id":"n1","title":"old"}]}'
    local status, raw, parsed = run_request({
        method = "DELETE",
        headers = { ["X-Notice-Token"] = "super-secret-token" }
    })
    assert(status == 200, "expected 200, got " .. tostring(status))
    assert(raw:find('"notices":[]', 1, true), "DELETE response missing notices:[]: " .. raw)
    assert(vfs[NOTICE_PATH]:find('"notices":[]', 1, true), "notice.json missing notices:[]: " .. tostring(vfs[NOTICE_PATH]))
    assert(not vfs[NOTICE_PATH]:find('"notices":{}', 1, true), "notice.json must not contain notices:{}")
    assert(count_tmp_files() == 0, "temp file leaked after DELETE")
    assert(parsed.data.version == 1)
end)

test("3. GET normalizes legacy corrupt notices:{} into notices:[] (W11)", function()
    vfs[NOTICE_PATH] = '{"version":3,"notices":{}}'
    local status, raw = run_request({ method = "GET" })
    assert(status == 200)
    assert(raw:find('"notices":[]', 1, true), "GET did not normalize {}: " .. raw)
end)

test("4. DELETE f:write failure returns HTTP 500 & keeps existing notice.json intact (W10)", function()
    local original = '{"version":1,"notices":[{"id":"keep_me","title":"Keep"}]}'
    vfs[NOTICE_PATH] = original
    faults.fail_write = "No space left on device"

    local status, _, parsed = run_request({
        method = "DELETE",
        headers = { ["X-Notice-Token"] = "super-secret-token" }
    })
    assert(status == 500, "expected 500, got " .. tostring(status))
    assert(parsed.code == 500 and parsed.message:find("No space left on device", 1, true))
    assert(vfs[NOTICE_PATH] == original, "existing notice.json must remain intact on f:write error")
    assert(count_tmp_files() == 0, "temp file should be cleaned up on write error")
end)

test("5. DELETE os.rename failure returns HTTP 500 & keeps existing notice.json intact (W10)", function()
    local original = '{"version":1,"notices":[{"id":"keep_me","title":"Keep"}]}'
    vfs[NOTICE_PATH] = original
    faults.fail_rename = "EXDEV permission denied"

    local status, _, parsed = run_request({
        method = "DELETE",
        headers = { ["X-Notice-Token"] = "super-secret-token" }
    })
    assert(status == 500, "expected 500, got " .. tostring(status))
    assert(parsed.code == 500 and parsed.message:find("EXDEV permission denied", 1, true))
    assert(vfs[NOTICE_PATH] == original, "existing notice.json must remain intact on rename error")
    assert(count_tmp_files() == 0, "temp file should be cleaned up on rename error")
end)

test("6. POST f:write and os.rename failures return HTTP 500 without partial overwrite (W10)", function()
    local original = '{"version":1,"notices":[{"id":"keep_me","title":"Keep"}]}'
    vfs[NOTICE_PATH] = original
    faults.fail_write = "Disk quota exceeded"

    local s1, _, p1 = run_request({
        method = "POST",
        headers = { ["X-Notice-Token"] = "super-secret-token" },
        body = cjson.encode({ title = "New Notice", content = "Body" })
    })
    assert(s1 == 500 and p1.code == 500 and vfs[NOTICE_PATH] == original)

    faults.fail_write = nil
    faults.fail_rename = "Read-only file system"
    local s2, _, p2 = run_request({
        method = "POST",
        headers = { ["X-Notice-Token"] = "super-secret-token" },
        body = cjson.encode({ title = "New Notice", content = "Body" })
    })
    assert(s2 == 500 and p2.code == 500 and vfs[NOTICE_PATH] == original)
    assert(count_tmp_files() == 0)
end)

test("7. Same-second POSTs produce distinct deterministic IDs and preserve existing notices (98/101)", function()
    local headers = { ["X-Notice-Token"] = "super-secret-token" }

    -- Publish notice A
    local s1, _, p1 = run_request({
        method = "POST",
        headers = headers,
        pid = 101,
        now = 1763210000.100000,
        body = cjson.encode({
            title = "Release v1.4.49",
            content = "Line1\\nLine2 https://example.com/a/n",
            actionUrl = "hub://tab/settings",
            actionText = "Update",
            frequency = "ONCE_PER_VERSION"
        })
    })
    assert(s1 == 200 and #p1.data.notices == 1)
    local id_a = p1.data.notices[1].id
    assert(id_a:match("^notice_%x+$"), "expected hex hash id, got: " .. tostring(id_a))

    -- Publish notice B in the exact same second
    local s2, _, p2 = run_request({
        method = "POST",
        headers = headers,
        pid = 102,
        now = 1763210000.200000,
        body = cjson.encode({
            title = "Maintenance Window",
            content = "Tonight 02:00",
            priority = 200
        })
    })
    assert(s2 == 200, "second POST failed")
    assert(#p2.data.notices == 2, "expected merge to preserve A alongside B, got " .. tostring(#p2.data.notices))
    local id_b = p2.data.notices[1].id
    assert(id_b ~= id_a, "same-second distinct notices collided on ID: " .. tostring(id_a))
    assert(p2.data.notices[2].id == id_a, "notice A was dropped")

    -- Updating explicit id_a replaces only A and retains B
    local s3, _, p3 = run_request({
        method = "POST",
        headers = headers,
        pid = 103,
        now = 1763210000.300000,
        body = cjson.encode({
            id = id_a,
            title = "Release v1.4.49 (Updated)",
            content = "Updated content"
        })
    })
    assert(s3 == 200 and #p3.data.notices == 2)
    assert(p3.data.notices[1].id == id_a and p3.data.notices[1].title == "Release v1.4.49 (Updated)")
    assert(p3.data.notices[2].id == id_b)

    -- Verify unique temp paths were generated
    assert(#seen_tmp_paths == 3 and seen_tmp_paths[1] ~= seen_tmp_paths[2] and seen_tmp_paths[2] ~= seen_tmp_paths[3])
    assert(count_tmp_files() == 0)
end)

test("8. POST fails closed on corrupted existing notice.json unless replace=true (98)", function()
    local headers = { ["X-Notice-Token"] = "super-secret-token" }
    vfs[NOTICE_PATH] = "{corrupt-json"

    local s1, _, p1 = run_request({
        method = "POST",
        headers = headers,
        body = cjson.encode({ title = "New", content = "Text" })
    })
    assert(s1 == 500 and p1.code == 500, "expected fail-closed 500, got " .. tostring(s1))
    assert(vfs[NOTICE_PATH] == "{corrupt-json", "corrupt notice.json must not be overwritten without replace=true")

    local s2, _, p2 = run_request({
        method = "POST",
        headers = headers,
        body = cjson.encode({ title = "Fresh", content = "Reset", replace = true })
    })
    assert(s2 == 200 and #p2.data.notices == 1 and p2.data.notices[1].title == "Fresh")
end)

test("9. POST rejects invalid startTime/endTime with HTTP 400 and accepts ISO-8601 (Issue 120)", function()
    local headers = { ["X-Notice-Token"] = "super-secret-token" }

    local bad_status, _, bad_parsed = run_request({
        method = "POST",
        headers = headers,
        body = cjson.encode({
            title = "Bad Window",
            content = "Body",
            startTime = "not-a-timestamp"
        })
    })
    assert(bad_status == 400 and bad_parsed.code == 400, "expected 400 for invalid startTime, got " .. tostring(bad_status))

    local good_status, _, good_parsed = run_request({
        method = "POST",
        headers = headers,
        body = cjson.encode({
            title = "Valid Window",
            content = "Body",
            startTime = "2026-11-18T12:00:00Z",
            endTime = "2026-11-25 18:30:00"
        })
    })
    assert(good_status == 200 and good_parsed.data.notices[1].filter.startTime == "2026-11-18T12:00:00Z")
end)

test("10. POST falls back to ngx.req.get_body_file() when body spills to temp file (W1)", function()
    local headers = { ["X-Notice-Token"] = "super-secret-token" }
    local long_body = string.rep("这是一段超长的公告正文用于触发缓冲落盘测试。", 400)
    local body_file = BODY_TMP_PREFIX .. "0001"
    vfs[body_file] = cjson.encode({
        title = "Large Spilled Notice",
        content = long_body
    })

    local status, _, parsed = run_request({
        method = "POST",
        headers = headers,
        body = nil,
        body_file = body_file
    })
    assert(status == 200 and parsed.code == 0, "expected 200 via get_body_file(), got " .. tostring(status))
    assert(parsed.data.notices[1].content == long_body, "spilled body content mismatch")

    -- 缺少缓冲且 body_file 读取失败时应明确返回 500，而不是误报 400 请求体不能为空
    local err_status, _, err_parsed = run_request({
        method = "POST",
        headers = headers,
        body = nil,
        body_file = BODY_TMP_PREFIX .. "missing"
    })
    assert(err_status == 500 and err_parsed.code == 500, "expected 500 when get_body_file fails to open, got " .. tostring(err_status))
end)

test("11. POST preserves literal \\n and /n while normalizing CRLF/CR to LF (N2)", function()
    local headers = { ["X-Notice-Token"] = "super-secret-token" }
    local raw_content = "第一行\r\nWindows路径 D:\\new\\nodejs\r支持 /n 写法 与 /n/ 测试，还有字面 \\n 转义串 /n"
    local expected_content = "第一行\nWindows路径 D:\\new\\nodejs\n支持 /n 写法 与 /n/ 测试，还有字面 \\n 转义串 /n"

    local status, _, parsed = run_request({
        method = "POST",
        headers = headers,
        body = cjson.encode({
            title = "Literal Escapes Preserved",
            content = raw_content
        })
    })
    assert(status == 200 and parsed.code == 0)
    assert(
        parsed.data.notices[1].content == expected_content,
        string.format("expected %q, got %q", expected_content, tostring(parsed.data.notices[1].content))
    )
end)

test("12. POST handles cjson.null optional fields & verify_auth enforces token", function()
    local unauth_status, _, unauth_parsed = run_request({
        method = "POST",
        headers = { ["X-Notice-Token"] = "wrong-token" },
        body = cjson.encode({ title = "Blocked" })
    })
    assert(unauth_status == 401 and unauth_parsed.code == 401, "expected 401 on wrong token")

    local status, _, parsed = run_request({
        method = "POST",
        headers = { ["X-Notice-Token"] = "super-secret-token" },
        body = '{"title":"Null Optional Fields","content":null,"type":null,"frequency":null,"actionText":null,"actionUrl":null,"imageUrl":null,"startTime":null,"endTime":null}'
    })
    assert(status == 200 and parsed.code == 0, "expected 200 when optional JSON fields are null, got " .. tostring(status))
    local item = parsed.data.notices[1]
    assert(item.type == "DIALOG", "expected type default DIALOG")
    assert(item.frequency == "ONCE", "expected frequency default ONCE")
    assert(item.content == "", "expected empty string content")
    assert(item.actions[1].actionType == "DISMISS" and item.actions[1].text == "我知道了")
end)

test("13. POST enforces 40-char UTF-8 title limit (Issue 189)", function()
    local headers = { ["X-Notice-Token"] = "super-secret-token" }
    local title_41 = string.rep("公", 41)
    local rej_status, _, rej_parsed = run_request({
        method = "POST",
        headers = headers,
        body = cjson.encode({
            title = title_41,
            content = "正文内容"
        })
    })
    assert(rej_status == 400 and rej_parsed.code == 400, "expected 400 for 41-char UTF-8 title, got " .. tostring(rej_status))

    local title_40 = string.rep("告", 40)
    local ok_status, _, ok_parsed = run_request({
        method = "POST",
        headers = headers,
        body = cjson.encode({
            title = "  " .. title_40 .. "  ",
            content = "正文内容"
        })
    })
    assert(ok_status == 200 and ok_parsed.code == 0, "expected 200 for trimmed 40-char UTF-8 title, got " .. tostring(ok_status))
    assert(ok_parsed.data.notices[1].title == title_40, "expected trimmed 40-char title saved")
end)

print(string.format("\nAll %d notice-admin API tests passed.", passed))
