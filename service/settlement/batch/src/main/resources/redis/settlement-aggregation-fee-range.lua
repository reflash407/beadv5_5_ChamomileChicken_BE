local slots, settlements, overflow = KEYS[1], KEYS[2], KEYS[3]
local settlement_bytes, fee_bytes, uuid_bytes = 52, 36, 16

if redis.call('EXISTS', slots, settlements, overflow) ~= 3 then
    return redis.error_reply('Settlement fee range keys are missing')
end

local function add_amounts(key, offset, base, fee)
    local updated = redis.call('BITFIELD', key, 'OVERFLOW', 'FAIL',
        'INCRBY', 'i64', offset + 64, base,
        'INCRBY', 'i64', offset + 128, fee,
        'INCRBY', 'i64', offset + 192, 1)
    return updated[1] and updated[2] and updated[3]
end

local function set_rate(key, offset, rate)
    -- Initialize the link at the end so empty counters and the link occupy one complete record.
    redis.call('BITFIELD', key, 'SET', 'i64', offset, rate, 'SET', 'u32', offset + 256, 0)
end

local function find_rate(settlement_offset, wanted_rate)
    local primary = redis.call('BITFIELD_RO', settlements,
        'GET', 'i64', settlement_offset, 'GET', 'u32', settlement_offset + 256)
    if primary[1] == wanted_rate then
        return settlements, settlement_offset
    end
    local head = primary[2]
    local link = head
    while link ~= 0 do
        local offset = (link - 1) * fee_bytes * 8
        local line = redis.call('BITFIELD_RO', overflow, 'GET', 'i64', offset, 'GET', 'u32', offset + 256)
        if line[1] == wanted_rate then
            return overflow, offset
        end
        if line[2] >= link then
            error('Invalid settlement fee chain')
        end
        link = line[2]
    end
    local offset = redis.call('STRLEN', overflow) * 8
    local new_link = offset / (fee_bytes * 8) + 1
    redis.call('BITFIELD', overflow, 'SET', 'i64', offset, wanted_rate, 'SET', 'u32', offset + 256, head)
    redis.call('BITFIELD', settlements, 'SET', 'u32', settlement_offset + 256, new_link)
    return overflow, offset
end

for index = 1, #ARGV, 4 do
    local settlement_id, rate = ARGV[index], tonumber(ARGV[index + 1])
    local slot = redis.call('HGET', slots, settlement_id)
    local key, offset
    if not slot then
        slot = redis.call('HINCRBY', slots, '~next', 1) - 1
        redis.call('HSET', slots, settlement_id, slot)
        local start = slot * settlement_bytes
        redis.call('SETRANGE', settlements, start, settlement_id)
        key, offset = settlements, (start + uuid_bytes) * 8
        set_rate(key, offset, rate)
    else
        key, offset = find_rate((slot * settlement_bytes + uuid_bytes) * 8, rate)
    end
    if not add_amounts(key, offset, ARGV[index + 2], ARGV[index + 3]) then
        return redis.error_reply('Settlement fee range integer overflow')
    end
end
return #ARGV / 4
