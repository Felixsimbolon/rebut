-- KEYS: category counter
-- ARGV: the value the caller read when the counter must be unchanged since, or '' when any value will do; delta
-- Adds a delta instead of writing a value, so a take or give back that lands in between is kept.
-- Replies MISSING, CHANGED or APPLIED.
local current = redis.call('GET', KEYS[1])
if not current then
  return 'MISSING'
end
if ARGV[1] ~= '' and current ~= ARGV[1] then
  return 'CHANGED'
end
redis.call('INCRBY', KEYS[1], ARGV[2])
return 'APPLIED'
