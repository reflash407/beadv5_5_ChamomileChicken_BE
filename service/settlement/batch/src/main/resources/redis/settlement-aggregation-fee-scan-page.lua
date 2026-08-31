local primary, overflow = KEYS[1], KEYS[2]
local record_bytes, link_byte = 28, 25
local overflow_bytes = redis.call('STRLEN', overflow)
local result = {}

-- Return one primary record followed by its extra rates, in the caller's slot order.
for _, slot in ipairs(ARGV) do
    local offset = tonumber(slot) * record_bytes
    local record = redis.call('GETRANGE', primary, offset, offset + record_bytes - 1)
    if #record ~= record_bytes then
        return redis.error_reply('Missing settlement fee primary record')
    end
    result[#result + 1] = record
    local link = struct.unpack('>I4', record, link_byte)
    while link ~= 0 do
        offset = (link - 1) * record_bytes
        if offset + record_bytes > overflow_bytes then
            return redis.error_reply('Missing settlement fee overflow record')
        end
        local extra = redis.call('GETRANGE', overflow, offset, offset + record_bytes - 1)
        result[#result + 1] = extra
        local next_link = struct.unpack('>I4', extra, link_byte)
        if next_link >= link then
            return redis.error_reply('Invalid settlement fee chain')
        end
        link = next_link
    end
end
return table.concat(result)
