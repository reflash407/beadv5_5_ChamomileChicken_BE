local slots = KEYS[1]
local totals = KEYS[2]
if redis.call('EXISTS', slots, totals) ~= 2 then
    return redis.error_reply('Settlement BITFIELD keys are missing')
end

local uuid_bytes = tonumber(ARGV[1])
local record_size = uuid_bytes + 24
local processed = 0

for index = 2, #ARGV, 3 do
    local settlement_id = ARGV[index]
    local slot = redis.call('HGET', slots, settlement_id)
    if not slot then
        slot = redis.call('HINCRBY', slots, '~next', 1) - 1
        redis.call('HSET', slots, settlement_id, slot)
        if uuid_bytes > 0 then
            redis.call('SETRANGE', totals, slot * record_size, settlement_id)
        end
    end

    local offset = (slot * record_size + uuid_bytes) * 8
    -- Redis parses increments as signed 64-bit integers. Lua only checks for overflow replies.
    local updated = redis.call('BITFIELD', totals, 'OVERFLOW', 'FAIL',
        'INCRBY', 'i64', offset, ARGV[index + 1],
        'INCRBY', 'i64', offset + 64, ARGV[index + 2],
        'INCRBY', 'i64', offset + 128, 1)
    if not updated[1] or not updated[2] or not updated[3] then
        return redis.error_reply('Settlement BITFIELD integer overflow')
    end
    processed = processed + 1
end
return processed
