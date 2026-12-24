-- KEYS: config, rooms, categories, lobby, drawn lobby
-- ARGV: event id, rate, token window ms, abandon ms, tick ms, opensAt ms ('' keeps what the room has), mode (FIXED
--   or ADAPTIVE), min rate, max rate, target p95 ms, max error share ('' for a fixed room), a fresh draw seed and its
--   commitment ('' without an opensAt), then the event's category ids
-- Opening an open room again only changes its settings; the queue and the tokens stay.
redis.call('HSET', KEYS[1], 'open', '1', 'rate', ARGV[2], 'tokenWindowMs', ARGV[3], 'abandonMs', ARGV[4],
  'tickMs', ARGV[5])
-- A different opening time is a new draw; sending the same one again must not redraw or lose the seed of the first.
if ARGV[6] ~= '' and redis.call('HGET', KEYS[1], 'opensAtMs') ~= ARGV[6] then
  -- Buyers already in the lobby have been shown a commitment. Replacing the seed under them would let whoever opens
  -- the room try seeds until one orders that lobby as they like, so then only the time moves.
  if redis.call('SCARD', KEYS[4]) == 0 then
    redis.call('HSET', KEYS[1], 'seed', ARGV[12], 'drawCommitment', ARGV[13])
  end
  redis.call('HSET', KEYS[1], 'opensAtMs', ARGV[6])
  redis.call('HDEL', KEYS[1], 'drawn', 'drawSeed', 'lobbySize', 'drawnAtMs')
  redis.call('DEL', KEYS[5])
end
redis.call('HDEL', KEYS[1], 'minRate', 'maxRate', 'targetP95Ms', 'maxErrorShare', 'lastWindowMs', 'lastP95Ms',
  'lastErrorShare', 'lastDirection', 'lastAdjustAtMs')
redis.call('HSET', KEYS[1], 'mode', ARGV[7])
if ARGV[7] == 'ADAPTIVE' then
  redis.call('HSET', KEYS[1], 'minRate', ARGV[8], 'maxRate', ARGV[9], 'targetP95Ms', ARGV[10],
    'maxErrorShare', ARGV[11])
end
redis.call('SADD', KEYS[2], ARGV[1])
for i = 14, #ARGV do
  redis.call('HSET', KEYS[3], ARGV[i], ARGV[1])
end
return 1
