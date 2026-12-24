-- KEYS: config, rooms, categories
-- ARGV: event id, rate, token window ms, abandon ms, tick ms, opensAt ms ('' keeps what the room has), then the
--   event's category ids
-- Opening an open room again only changes its settings; the queue and the tokens stay.
redis.call('HSET', KEYS[1], 'open', '1', 'rate', ARGV[2], 'tokenWindowMs', ARGV[3], 'abandonMs', ARGV[4],
  'tickMs', ARGV[5])
-- A different opening time is a new draw; sending the same one again must not redraw or lose the seed of the first.
if ARGV[6] ~= '' and redis.call('HGET', KEYS[1], 'opensAtMs') ~= ARGV[6] then
  redis.call('HSET', KEYS[1], 'opensAtMs', ARGV[6])
  redis.call('HDEL', KEYS[1], 'drawn', 'drawSeed', 'lobbySize', 'drawnAtMs')
end
redis.call('SADD', KEYS[2], ARGV[1])
for i = 7, #ARGV do
  redis.call('HSET', KEYS[3], ARGV[i], ARGV[1])
end
return 1
