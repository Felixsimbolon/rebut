-- KEYS: config, categories, soldout
-- ARGV: event id, '1' when every category shows 0 available, flag ttl ms, then the category ids Inventory lists now
-- Categories added after the room opened join the map here, so they cannot be ordered around the room.
if redis.call('HGET', KEYS[1], 'open') ~= '1' then
  return 0
end
for i = 4, #ARGV do
  redis.call('HSET', KEYS[2], ARGV[i], ARGV[1])
end
if ARGV[2] == '1' then
  redis.call('SET', KEYS[3], '1', 'PX', ARGV[3])
else
  redis.call('DEL', KEYS[3])
end
return 1
