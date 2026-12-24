-- KEYS: config, adjust guard
-- ARGV: adjust interval ms, window ms, health key prefix
-- Hands the last complete window to one caller per interval and room: the window start, then its field, count pairs.
local mode = redis.call('HMGET', KEYS[1], 'open', 'mode', 'lastWindowMs')
if mode[1] ~= '1' or mode[2] ~= 'ADAPTIVE' then
  return {}
end
if not redis.call('SET', KEYS[2], '1', 'NX', 'PX', ARGV[1]) then
  return {}
end
local windowMs = tonumber(ARGV[2])
local t = redis.call('TIME')
local nowMs = t[1] * 1000 + math.floor(t[2] / 1000)
local start = math.floor(nowMs / windowMs) * windowMs - windowMs
-- An interval shorter than the window must not judge the same window twice.
if mode[3] and tonumber(mode[3]) >= start then
  return {}
end
local startText = string.format('%.0f', start)
local reply = {startText}
for _, value in ipairs(redis.call('HGETALL', ARGV[3] .. startText)) do
  reply[#reply + 1] = value
end
return reply
