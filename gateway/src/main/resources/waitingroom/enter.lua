-- KEYS: config, queue, seq, seen, soldout, lobby
-- ARGV: buyer, join ('1' joins, '0' only looks), token key prefix, the buyer's lobby member
-- Joining and looking share one script so a buyer is never queued twice and position is read in the same step.
local config, queue, seq, seen, soldout, lobby = KEYS[1], KEYS[2], KEYS[3], KEYS[4], KEYS[5], KEYS[6]
local buyer, join, tokenPrefix, member = ARGV[1], ARGV[2], ARGV[3], ARGV[4]

local cfg = redis.call('HMGET', config, 'open', 'rate', 'abandonMs', 'opensAtMs', 'drawn', 'drawCommitment',
  'drawSeed', 'lobbySize', 'drawnAtMs')
if cfg[1] ~= '1' then
  return {'CLOSED'}
end

-- Once a room has been drawn, an answer ends with what it takes to check the draw.
local function answer(reply)
  if cfg[5] == '1' then
    reply[#reply + 1] = 'DRAW'
    for i = 6, 9 do
      reply[#reply + 1] = cfg[i]
    end
  end
  return reply
end

local tokenKey = tokenPrefix .. buyer
local token = redis.call('HMGET', tokenKey, 'token', 'expiresAt')
if token[1] then
  -- 1 only on the first read of this token, so the gateway can count buyers who saw ADMITTED.
  return answer({'ADMITTED', token[1], token[2], redis.call('HSETNX', tokenKey, 'read', '1')})
end

local t = redis.call('TIME')
local nowMs = t[1] * 1000 + math.floor(t[2] / 1000)
local opensAt = tonumber(cfg[4])
local undrawn = opensAt ~= nil and cfg[5] ~= '1'
-- Scores from here up are buyers who came after opensAt but before the draw ran; the draw puts them behind the lobby.
local late = 1099511627776

local rank = redis.call('ZRANK', queue, buyer)
local inLobby = undrawn and redis.call('SISMEMBER', lobby, member) == 1
-- A buyer told SOLD_OUT stops polling, so leaving them queued would hand them a token if tickets come back.
if redis.call('EXISTS', soldout) == 1 then
  if rank then
    redis.call('ZREM', queue, buyer)
    redis.call('ZREM', seen, buyer)
  end
  if inLobby then
    redis.call('SREM', lobby, member)
  end
  return answer({'SOLD_OUT', (rank or inLobby) and 1 or 0})
end
if inLobby then
  return {'LOBBY', opensAt, opensAt - nowMs, tonumber(cfg[3]), 0, cfg[6]}
end
if rank then
  redis.call('ZADD', seen, string.format('%.0f', nowMs), buyer)
end

local joined = 0
if not rank then
  if join ~= '1' then
    return {'NOT_IN_QUEUE'}
  end
  if undrawn and nowMs < opensAt then
    redis.call('SADD', lobby, member)
    return {'LOBBY', opensAt, opensAt - nowMs, tonumber(cfg[3]), 1, cfg[6]}
  end
  local score = redis.call('INCR', seq)
  if undrawn then
    score = score + late
  end
  redis.call('ZADD', queue, string.format('%.0f', score), buyer)
  redis.call('ZADD', seen, string.format('%.0f', nowMs), buyer)
  rank = redis.call('ZRANK', queue, buyer)
  joined = 1
end
local position = rank + 1
if undrawn and tonumber(redis.call('ZSCORE', queue, buyer)) >= late then
  position = position + redis.call('SCARD', lobby)
end
return answer({'WAITING', position, redis.call('ZCARD', queue), tonumber(cfg[2]), tonumber(cfg[3]), joined})
