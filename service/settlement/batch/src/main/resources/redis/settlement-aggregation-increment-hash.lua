local gross = KEYS[1]
local fee = KEYS[2]
local count = KEYS[3]
if redis.call('EXISTS', gross, fee, count) ~= 3 then
    return redis.error_reply('Settlement aggregation hashes are missing')
end

local processed = 0
for index = 1, #ARGV, 3 do
    local settlement_id = ARGV[index]
    redis.call('HINCRBY', gross, settlement_id, ARGV[index + 1])
    redis.call('HINCRBY', fee, settlement_id, ARGV[index + 2])
    redis.call('HINCRBY', count, settlement_id, 1)
    processed = processed + 1
end
return processed
