local hash = KEYS[1]
local settlement_ids = KEYS[2]
if redis.call('EXISTS', hash, settlement_ids) ~= 2 then
    return redis.error_reply('Settlement aggregation keys are missing')
end

local processed = 0
for index = 1, #ARGV, 4 do
    local settlement_id = ARGV[index]
    local prefix = settlement_id .. ':'
    -- Pass amounts as decimal strings so Redis parses them as signed 64-bit integers.
    redis.call('HINCRBY', hash, prefix .. 'gross', ARGV[index + 1])
    redis.call('HINCRBY', hash, prefix .. 'fee', ARGV[index + 2])
    redis.call('HINCRBY', hash, prefix .. 'net', ARGV[index + 3])
    redis.call('HINCRBY', hash, prefix .. 'count', 1)
    redis.call('ZADD', settlement_ids, 0, settlement_id)
    processed = processed + 1
end
return processed
