local key = KEYS[1]
for i = 1, #ARGV, 4 do
    local id, rate = ARGV[i], ARGV[i + 1]
    local field = id .. ':' .. rate
    local count = redis.call('HINCRBY', key, field .. ':count', 1)
    if count == 1 then
        local rates = redis.call('HGET', key, id)
        redis.call('HSET', key, id, rates and rates .. ',' .. rate or rate)
    end
    redis.call('HINCRBY', key, field .. ':base', ARGV[i + 2])
    redis.call('HINCRBY', key, field .. ':fee', ARGV[i + 3])
end
redis.call('EXPIRE', key, 86400)
return #ARGV / 4
