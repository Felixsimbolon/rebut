-- KEYS: idempotency mark, category counter, set of categories waiting for a counter
-- ARGV: quantity, mark lifetime in ms, category id
-- Replies KNOWN (key seen, nothing taken), NO_COUNTER, TURNED_AWAY or PASSED.
if redis.call('EXISTS', KEYS[1]) == 1 then
  return 'KNOWN'
end

if not redis.call('GET', KEYS[2]) then
  redis.call('SADD', KEYS[3], ARGV[3])
  return 'NO_COUNTER'
end

local left = redis.call('DECRBY', KEYS[2], ARGV[1])
if left < 0 then
  redis.call('INCRBY', KEYS[2], ARGV[1])
  return 'TURNED_AWAY'
end

redis.call('SET', KEYS[1], '1', 'PX', ARGV[2])
return 'PASSED'
