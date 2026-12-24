-- KEYS: config, rooms, categories, queue, seen, admitted, seq, soldout, lobby, drawn lobby, adjust guard
-- ARGV: event id, token key prefix
if redis.call('EXISTS', KEYS[1]) == 0 then
  return 0
end
-- Tokens of a closed room must not work again if the room is reopened inside their window.
for _, buyer in ipairs(redis.call('ZRANGE', KEYS[6], 0, -1)) do
  redis.call('DEL', ARGV[2] .. buyer)
end
local mapped = redis.call('HGETALL', KEYS[3])
for i = 1, #mapped, 2 do
  if mapped[i + 1] == ARGV[1] then
    redis.call('HDEL', KEYS[3], mapped[i])
  end
end
redis.call('SREM', KEYS[2], ARGV[1])
redis.call('DEL', KEYS[1], KEYS[4], KEYS[5], KEYS[6], KEYS[7], KEYS[8], KEYS[9], KEYS[10], KEYS[11])
return 1
