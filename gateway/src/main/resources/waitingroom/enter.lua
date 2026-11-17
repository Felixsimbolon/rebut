-- KEYS: config, queue, seq, seen, soldout
-- ARGV: buyer, join ('1' joins, '0' only looks), token key prefix
-- Joining and looking share one script so a buyer is never queued twice and position is read in the same step.
local config, queue, seq, seen, soldout = KEYS[1], KEYS[2], KEYS[3], KEYS[4], KEYS[5]
local buyer, join, tokenPrefix = ARGV[1], ARGV[2], ARGV[3]

local cfg = redis.call('HMGET', config, 'open', 'rate', 'abandonMs')
if cfg[1] ~= '1' then
  return {'CLOSED'}
end

local token = redis.call('HMGET', tokenPrefix .. buyer, 'token', 'expiresAt')
if token[1] then
  return {'ADMITTED', token[1], token[2]}
end

local t = redis.call('TIME')
local nowMs = string.format('%.0f', t[1] * 1000 + math.floor(t[2] / 1000))

local rank = redis.call('ZRANK', queue, buyer)
if rank then
  redis.call('ZADD', seen, nowMs, buyer)
end
if redis.call('EXISTS', soldout) == 1 then
  return {'SOLD_OUT'}
end

local joined = 0
if not rank then
  if join ~= '1' then
    return {'NOT_IN_QUEUE'}
  end
  redis.call('ZADD', queue, redis.call('INCR', seq), buyer)
  redis.call('ZADD', seen, nowMs, buyer)
  rank = redis.call('ZRANK', queue, buyer)
  joined = 1
end
return {'WAITING', rank + 1, redis.call('ZCARD', queue), tonumber(cfg[2]), tonumber(cfg[3]), joined}
