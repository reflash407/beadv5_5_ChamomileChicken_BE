local settlements, overflow = KEYS[1], KEYS[2]
local settlement_bytes, fee_bytes = 52, 36
local start, count = tonumber(ARGV[1]) * settlement_bytes, tonumber(ARGV[2])
local primary = redis.call('GETRANGE', settlements, start, start + count * settlement_bytes - 1)
if #primary ~= count * settlement_bytes then
    return redis.error_reply('Settlement fee range page is missing')
end

-- Start with the whole settlement range. Append overflow records in settlement order.
local result = {primary}
local overflow_bytes = redis.call('STRLEN', overflow)
for index = settlement_bytes, #primary, settlement_bytes do
    local link = struct.unpack('>I4', primary, index - 3)
    while link ~= 0 do
        local offset = (link - 1) * fee_bytes
        if offset + fee_bytes > overflow_bytes then
            return redis.error_reply('Settlement fee record is missing')
        end
        local line = redis.call('GETRANGE', overflow, offset, offset + fee_bytes - 1)
        result[#result + 1] = line
        local next_link = struct.unpack('>I4', line, fee_bytes - 3)
        if next_link >= link then
            return redis.error_reply('Invalid settlement fee chain')
        end
        link = next_link
    end
end
return table.concat(result)
