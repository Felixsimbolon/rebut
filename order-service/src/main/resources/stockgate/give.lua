-- KEYS: category counter
-- ARGV: quantity
-- A counter that is gone stays gone: INCRBY would create it holding only this quantity.
if redis.call('EXISTS', KEYS[1]) == 0 then
  return 0
end
redis.call('INCRBY', KEYS[1], ARGV[1])
return 1
