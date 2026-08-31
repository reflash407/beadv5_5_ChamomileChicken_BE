local result = {}
for _, id in ipairs(ARGV) do
    local rates = redis.call('HGET', KEYS[1], id)
    if not rates then
        return redis.error_reply('Missing fee statement for ' .. id)
    end
    for rate in string.gmatch(rates, '[^,]+') do
        local field = id .. ':' .. rate
        local amounts = redis.call('HMGET', KEYS[1], field .. ':base', field .. ':fee', field .. ':count')
        table.insert(result, table.concat({id, rate, amounts[1], amounts[2], amounts[3]}, '|'))
    end
end
return table.concat(result, '\n')
