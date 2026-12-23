local cjson = require "cjson.safe"

local _M = {}
_M.empty_array = cjson.empty_array
assert(type(_M.empty_array) == "userdata" or type(_M.empty_array) == "table", "cjson.empty_array must be available")

function _M.encode(val)
    return cjson.encode(val)
end

function _M.decode(str)
    if not str or str == "" then return nil, "empty input" end
    return cjson.decode(str)
end

function _M.send(http_status, tbl)
    ngx.status = http_status
    ngx.header["Content-Type"] = "application/json; charset=utf-8"
    ngx.say(cjson.encode(tbl))
    ngx.exit(http_status)
end

function _M.error(http_status, code, message, field, request_id)
    local err = {
        code = code,
        message = message,
        request_id = request_id
    }
    if field and field ~= "" then
        err.field = field
    end
    _M.send(http_status, err)
end

return _M
