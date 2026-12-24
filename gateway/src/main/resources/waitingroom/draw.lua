-- KEYS: config, drawn lobby
-- The public record of a lottery: the opening time and the commitment, and once drawn the seed, the lobby size, the
-- draw time and the hashed buyer ids in drawn order. Nothing of the seed before the draw.
local cfg = redis.call('HMGET', KEYS[1], 'open', 'opensAtMs', 'drawn', 'drawCommitment', 'drawSeed', 'lobbySize',
  'drawnAtMs')
if cfg[1] ~= '1' or not cfg[2] then
  return {}
end
if cfg[3] ~= '1' then
  return {cfg[2], cfg[4]}
end
local reply = {cfg[2], cfg[4], cfg[5], cfg[6], cfg[7]}
for _, hash in ipairs(redis.call('LRANGE', KEYS[2], 0, -1)) do
  reply[#reply + 1] = hash
end
return reply
