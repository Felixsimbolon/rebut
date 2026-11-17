-- KEYS: config, token key
-- ARGV: presented token
-- A room that is already closed in Redis lets the order through, even if this instance has not noticed yet.
if redis.call('HGET', KEYS[1], 'open') ~= '1' then
  return 'ROOM_CLOSED'
end
if ARGV[1] == '' then
  return 'MISSING'
end
if redis.call('HGET', KEYS[2], 'token') == ARGV[1] then
  return 'VALID'
end
return 'INVALID'
