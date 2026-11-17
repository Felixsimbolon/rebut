-- KEYS: config, queue, seen, admitted, soldout
-- ARGV: token key prefix, tick lock prefix, sweep limit, then one fresh token per buyer that may be admitted
-- The tick number comes from Redis time, so instances with different clocks still agree on which tick it is.
local config, queue, seen, admitted, soldout = KEYS[1], KEYS[2], KEYS[3], KEYS[4], KEYS[5]
local tokenPrefix, lockPrefix, sweepLimit = ARGV[1], ARGV[2], tonumber(ARGV[3])

local cfg = redis.call('HMGET', config, 'open', 'rate', 'tokenWindowMs', 'abandonMs', 'tickMs')
if cfg[1] ~= '1' then
  return {'CLOSED'}
end
local rate, window, abandon, tickMs = tonumber(cfg[2]), tonumber(cfg[3]), tonumber(cfg[4]), tonumber(cfg[5])

local t = redis.call('TIME')
local nowMs = t[1] * 1000 + math.floor(t[2] / 1000)
local tick = math.floor(nowMs / tickMs)

if not redis.call('SET', lockPrefix .. string.format('%.0f', tick), '1', 'NX', 'PX', tickMs * 2) then
  return {'LOCKED'}
end

redis.call('ZREMRANGEBYSCORE', admitted, '-inf', string.format('%.0f', nowMs))

local stale = redis.call('ZRANGEBYSCORE', seen, '-inf', string.format('%.0f', nowMs - abandon), 'LIMIT', 0, sweepLimit)
for _, buyer in ipairs(stale) do
  redis.call('ZREM', queue, buyer)
  redis.call('ZREM', seen, buyer)
end

if redis.call('EXISTS', soldout) == 1 then
  return {'SOLD_OUT', 0, #stale, redis.call('ZCARD', queue)}
end

local batch = math.min(math.ceil(rate * tickMs / 1000), #ARGV - 3)
local expiresAt = string.format('%.0f', nowMs + window)
local heads = {}
if batch > 0 then
  heads = redis.call('ZRANGE', queue, 0, batch - 1)
end
for i, buyer in ipairs(heads) do
  redis.call('ZREM', queue, buyer)
  redis.call('ZREM', seen, buyer)
  local key = tokenPrefix .. buyer
  redis.call('HSET', key, 'token', ARGV[3 + i], 'expiresAt', expiresAt, 'tick', string.format('%.0f', tick))
  redis.call('PEXPIRE', key, window)
  redis.call('ZADD', admitted, expiresAt, buyer)
end
return {'OK', #heads, #stale, redis.call('ZCARD', queue)}
