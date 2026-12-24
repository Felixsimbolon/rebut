-- KEYS: config, queue, seen, admitted, soldout, lobby, drawn lobby, seq
-- ARGV: token key prefix, tick lock prefix, sweep limit, then one fresh token per buyer that may be admitted
-- The tick number comes from Redis time, so instances with different clocks still agree on which tick it is.
local config, queue, seen, admitted, soldout = KEYS[1], KEYS[2], KEYS[3], KEYS[4], KEYS[5]
local lobby, drawnLobby, seq = KEYS[6], KEYS[7], KEYS[8]
local tokenPrefix, lockPrefix, sweepLimit = ARGV[1], ARGV[2], tonumber(ARGV[3])

local cfg = redis.call('HMGET', config, 'open', 'rate', 'tokenWindowMs', 'abandonMs', 'tickMs', 'opensAtMs', 'drawn',
  'seed')
if cfg[1] ~= '1' then
  return {'CLOSED'}
end
local rate, window, abandon, tickMs = tonumber(cfg[2]), tonumber(cfg[3]), tonumber(cfg[4]), tonumber(cfg[5])

local t = redis.call('TIME')
local nowMs = t[1] * 1000 + math.floor(t[2] / 1000)
local tick = math.floor(nowMs / tickMs)

if not redis.call('SET', lockPrefix .. string.format('%.0f', tick), '1', 'NX', 'PX', tickMs * 2) then
  return {'LOCKED'}
end

redis.call('ZREMRANGEBYSCORE', admitted, '-inf', string.format('%.0f', nowMs))

local stale = redis.call('ZRANGEBYSCORE', seen, '-inf', string.format('%.0f', nowMs - abandon), 'LIMIT', 0, sweepLimit)
for _, buyer in ipairs(stale) do
  redis.call('ZREM', queue, buyer)
  redis.call('ZREM', seen, buyer)
end

-- xorshift128. LotteryDraw.java does the same steps, so anyone holding the seed and the lobby can redo the draw.
local function generator(hex)
  local s = {}
  for i = 1, 4 do
    s[i] = bit.tobit(tonumber(string.sub(hex, i * 8 - 7, i * 8), 16))
  end
  return function()
    local v = bit.bxor(s[1], bit.lshift(s[1], 11))
    s[1], s[2], s[3] = s[2], s[3], s[4]
    s[4] = bit.bxor(s[4], bit.rshift(s[4], 19), v, bit.rshift(v, 8))
    return s[4] % 4294967296
  end
end

local drawn, seed = -1, ''
local opensAt = tonumber(cfg[6])
if opensAt ~= nil and cfg[7] ~= '1' and nowMs >= opensAt then
  local late = 1099511627776
  local behind = redis.call('ZRANGEBYSCORE', queue, string.format('%.0f', late), '+inf')
  -- A member is the SHA-256 of the buyer id, a colon and the id. A set has no order of its own, so the draw starts
  -- from the sorted members: from the order of the hashes, which is all the public list shows and so all that anyone
  -- needs to redo the shuffle.
  local members = redis.call('SMEMBERS', lobby)
  table.sort(members)
  -- Chosen when the opening time was set, so it cannot be picked to suit who turned up.
  seed = cfg[8]
  local next32 = generator(seed)
  for i = #members, 2, -1 do
    local j = next32() % i + 1
    members[i], members[j] = members[j], members[i]
  end
  -- The abandon timeout of a lobby buyer starts now, so joining early is never held against them.
  local nowText = string.format('%.0f', nowMs)
  for _, member in ipairs(members) do
    local buyer = string.sub(member, 66)
    redis.call('ZADD', queue, redis.call('INCR', seq), buyer)
    redis.call('ZADD', seen, nowText, buyer)
    redis.call('RPUSH', drawnLobby, string.sub(member, 1, 64))
  end
  for _, buyer in ipairs(behind) do
    redis.call('ZADD', queue, redis.call('INCR', seq), buyer)
  end
  redis.call('DEL', lobby)
  drawn = #members
  redis.call('HSET', config, 'drawn', '1', 'drawSeed', seed, 'lobbySize', drawn, 'drawnAtMs', nowText)
end

if redis.call('EXISTS', soldout) == 1 then
  return {'SOLD_OUT', 0, #stale, redis.call('ZCARD', queue), drawn, seed}
end

local batch = math.min(math.ceil(rate * tickMs / 1000), #ARGV - 3)
local expiresAt = string.format('%.0f', nowMs + window)
local heads = {}
if batch > 0 then
  heads = redis.call('ZRANGE', queue, 0, batch - 1)
end
for i, buyer in ipairs(heads) do
  redis.call('ZREM', queue, buyer)
  redis.call('ZREM', seen, buyer)
  local key = tokenPrefix .. buyer
  redis.call('HSET', key, 'token', ARGV[3 + i], 'expiresAt', expiresAt, 'tick', string.format('%.0f', tick))
  redis.call('PEXPIRE', key, window)
  redis.call('ZADD', admitted, expiresAt, buyer)
end
return {'OK', #heads, #stale, redis.call('ZCARD', queue), drawn, seed}
