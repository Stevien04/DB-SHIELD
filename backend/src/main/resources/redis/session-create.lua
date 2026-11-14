-- A single hash per exact username; Redis serializes create/revoke-all.
local now = redis.call('TIME')
local millis = tonumber(now[1]) * 1000 + math.floor(tonumber(now[2]) / 1000)
local expires = tonumber(ARGV[3])
if expires <= millis then return 0 end
local all = redis.call('HGETALL', KEYS[1])
for i = 1, #all, 2 do
    local expiry = tonumber(string.match(all[i+1], ':(%d+)$'))
    if not expiry or expiry <= millis then redis.call('HDEL', KEYS[1], all[i]) end
end
if redis.call('HLEN', KEYS[1]) >= 100 then return -1 end
local oldttl = redis.call('PTTL', KEYS[1])
redis.call('HSET', KEYS[1], ARGV[1], ARGV[2] .. ':' .. ARGV[3])
redis.call('PEXPIRE', KEYS[1], math.max(oldttl, expires - millis))
return 1
