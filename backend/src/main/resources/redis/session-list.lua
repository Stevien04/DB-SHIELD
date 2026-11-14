local now = redis.call('TIME')
local millis = tonumber(now[1]) * 1000 + math.floor(tonumber(now[2]) / 1000)
local all = redis.call('HGETALL', KEYS[1])
local result = {}
for i = 1, #all, 2 do
    local expires = tonumber(string.match(all[i+1], ':(%d+)$'))
    if expires and expires > millis then
        table.insert(result, all[i])
        table.insert(result, all[i+1])
    else
        redis.call('HDEL', KEYS[1], all[i])
    end
end
return result
