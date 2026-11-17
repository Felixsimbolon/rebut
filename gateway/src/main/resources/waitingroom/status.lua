-- KEYS: config, queue, admitted, soldout
local cfg = redis.call('HMGET', KEYS[1], 'open', 'rate', 'tokenWindowMs', 'abandonMs', 'tickMs')
if cfg[1] ~= '1' then
  return {}
end
local t = redis.call('TIME')
local nowMs = string.format('%.0f', t[1] * 1000 + math.floor(t[2] / 1000))
return {tonumber(cfg[2]), tonumber(cfg[3]), tonumber(cfg[4]), tonumber(cfg[5]), redis.call('ZCARD', KEYS[2]),
  redis.call('ZCOUNT', KEYS[3], '(' .. nowMs, '+inf'), redis.call('EXISTS', KEYS[4])}
