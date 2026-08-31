local slots, primary, overflow = KEYS[1], KEYS[2], KEYS[3]
local record_bytes = 28
local link_bit = 192

if redis.call('EXISTS', slots, primary, overflow) ~= 3 then
    return redis.error_reply('Settlement fee scan keys are missing')
end

local function write_header(key, offset, rate, next_link)
    redis.call('BITFIELD', key, 'SET', 'i32', offset, rate, 'SET', 'u32', offset + link_bit, next_link)
end

local function locate_fee_slot(primary_offset, rate)
    local record = redis.call('BITFIELD_RO', primary,
        'GET', 'i32', primary_offset, 'GET', 'u32', primary_offset + link_bit)
    if record[1] == rate then
        return primary, primary_offset
    end

    local head = record[2]
    local link = head
    local overflow_bytes = redis.call('STRLEN', overflow)
    while link ~= 0 do
        local byte_offset = (link - 1) * record_bytes
        if byte_offset + record_bytes > overflow_bytes then
            error('Missing settlement fee overflow record')
        end
        local offset = byte_offset * 8
        local line = redis.call('BITFIELD_RO', overflow, 'GET', 'i32', offset, 'GET', 'u32', offset + link_bit)
        if line[1] == rate then
            return overflow, offset
        end
        if line[2] >= link then
            error('Invalid settlement fee chain')
        end
        link = line[2]
    end

    local offset = overflow_bytes * 8
    local new_link = overflow_bytes / record_bytes + 1
    write_header(overflow, offset, rate, head)
    redis.call('BITFIELD', primary, 'SET', 'u32', primary_offset + link_bit, new_link)
    return overflow, offset
end

local function accumulate(key, offset, base, fee)
    local amounts = redis.call('BITFIELD', key, 'OVERFLOW', 'FAIL',
        'INCRBY', 'i64', offset + 32, base,
        'INCRBY', 'i64', offset + 96, fee,
        'INCRBY', 'u32', offset + 160, 1)
    return amounts[1] and amounts[2] and amounts[3]
end

for index = 1, #ARGV, 4 do
    local id, rate = ARGV[index], tonumber(ARGV[index + 1])
    if not rate or rate < -2147483648 or rate > 2147483647 then
        return redis.error_reply('Settlement fee rate exceeds compact record capacity')
    end
    local slot = redis.call('HGET', slots, id)
    local key, offset
    if not slot then
        slot = redis.call('HINCRBY', slots, '~next', 1) - 1
        offset = slot * record_bytes * 8
        key = primary
        write_header(primary, offset, rate, 0)
        redis.call('HSET', slots, id, slot)
    else
        key, offset = locate_fee_slot(slot * record_bytes * 8, rate)
    end
    if not accumulate(key, offset, ARGV[index + 2], ARGV[index + 3]) then
        return redis.error_reply('Settlement fee scan integer overflow')
    end
end
return #ARGV / 4
