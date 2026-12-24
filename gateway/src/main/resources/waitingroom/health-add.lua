-- ARGV: health key prefix, window ms, ttl ms, then field, count pairs
-- Windows are cut by Redis time, so instances with different clocks add into the same hash.
local prefix, windowMs = ARGV[1], tonumber(ARGV[2])
local t = redis.call('TIME')
local nowMs = t[1] * 1000 + math.floor(t[2] / 1000)
local key = prefix .. string.format('%.0f', math.floor(nowMs / windowMs) * windowMs)
for i = 4, #ARGV, 2 do
  redis.call('HINCRBY', key, ARGV[i], ARGV[i + 1])
end
redis.call('PEXPIRE', key, ARGV[3])
return 1
