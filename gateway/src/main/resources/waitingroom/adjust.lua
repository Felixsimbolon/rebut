-- KEYS: config
-- ARGV: rate the decision started from, new rate, window start ms, p95 ms, error share, direction (UP, DOWN, KEEP)
local cfg = redis.call('HMGET', KEYS[1], 'open', 'mode', 'rate')
-- The admin may have changed or closed the room since the window was read; their setting wins.
if cfg[1] ~= '1' or cfg[2] ~= 'ADAPTIVE' or cfg[3] ~= ARGV[1] then
  return 0
end
redis.call('HSET', KEYS[1], 'lastWindowMs', ARGV[3], 'lastP95Ms', ARGV[4], 'lastErrorShare', ARGV[5])
if ARGV[6] ~= 'KEEP' then
  local t = redis.call('TIME')
  redis.call('HSET', KEYS[1], 'rate', ARGV[2], 'lastDirection', ARGV[6],
    'lastAdjustAtMs', string.format('%.0f', t[1] * 1000 + math.floor(t[2] / 1000)))
end
return 1
