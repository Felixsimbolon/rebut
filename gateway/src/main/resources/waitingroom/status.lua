-- KEYS: config, queue, admitted, soldout, lobby
-- Returns the live counts and then every config field as name, value pairs.
if redis.call('HGET', KEYS[1], 'open') ~= '1' then
  return {}
end
local t = redis.call('TIME')
local nowMs = string.format('%.0f', t[1] * 1000 + math.floor(t[2] / 1000))
local reply = {redis.call('ZCARD', KEYS[2]), redis.call('ZCOUNT', KEYS[3], '(' .. nowMs, '+inf'),
  redis.call('EXISTS', KEYS[4]), redis.call('SCARD', KEYS[5])}
for _, value in ipairs(redis.call('HGETALL', KEYS[1])) do
  reply[#reply + 1] = value
end
return reply
