local value = redis.call('HGET', KEYS[1], ARGV[1])
if not value then return 0 end
local now = redis.call('TIME')
local millis = tonumber(now[1]) * 1000 + math.floor(tonumber(now[2]) / 1000)
local expires = tonumber(string.match(value, ':(%d+)$'))
if not expires or expires <= millis then
    redis.call('HDEL', KEYS[1], ARGV[1])
    return 0
end
return 1
