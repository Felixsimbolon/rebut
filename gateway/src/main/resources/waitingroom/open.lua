-- KEYS: config, rooms, categories
-- ARGV: event id, rate, token window ms, abandon ms, tick ms, then the event's category ids
-- Opening an open room again only changes its settings; the queue and the tokens stay.
redis.call('HSET', KEYS[1], 'open', '1', 'rate', ARGV[2], 'tokenWindowMs', ARGV[3], 'abandonMs', ARGV[4],
  'tickMs', ARGV[5])
redis.call('SADD', KEYS[2], ARGV[1])
for i = 6, #ARGV do
  redis.call('HSET', KEYS[3], ARGV[i], ARGV[1])
end
return 1
