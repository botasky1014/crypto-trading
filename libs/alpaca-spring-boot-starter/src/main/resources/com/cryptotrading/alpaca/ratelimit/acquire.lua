-- Two-level token bucket of the platform's Alpaca key (design.md 5.6). Runs atomically in Redis:
-- either every bucket involved is charged one token, or none is.
--
-- KEYS[1]  global bucket
-- KEYS[2]  user bucket (only for user orders; checked first)
-- ARGV[1]  global capacity
-- ARGV[2]  user capacity
-- ARGV[3]  refill period in ms (an empty bucket is full again after this time)
-- ARGV[4]  share of the global capacity, in percent, that must remain for this call (0 for orders)
--
-- A bucket is a hash: tokens (fractional), ts (ms of the last refill), frozen_until (ms, after a 429).
-- Time comes from Redis, so every service instance uses the same clock.
--
-- Returns {allowed (1 / 0), rejecting bucket ("" / "global" / "user"), retry after (ms),
--          global tokens left (string)}.

local time = redis.call('TIME')
local now = tonumber(time[1]) * 1000 + math.floor(tonumber(time[2]) / 1000)

local global_capacity = tonumber(ARGV[1])
local user_capacity = tonumber(ARGV[2])
local period = tonumber(ARGV[3])
local reserve_percent = tonumber(ARGV[4])

-- Current tokens after refilling, the refill time stamp, and the end of a freeze (0 if none).
-- While frozen, ts lies in the future, so nothing is refilled before the freeze ends.
local function load(key, capacity)
  local fields = redis.call('HMGET', key, 'tokens', 'ts', 'frozen_until')
  local tokens = tonumber(fields[1])
  local ts = tonumber(fields[2])
  local frozen_until = tonumber(fields[3]) or 0
  if tokens == nil or ts == nil then
    return capacity, now, frozen_until
  end
  if now > ts then
    tokens = tokens + (now - ts) * capacity / period
    ts = now
  end
  return math.min(capacity, tokens), ts, frozen_until
end

local function store(key, tokens, ts, frozen_until)
  redis.call('HSET', key, 'tokens', tostring(tokens), 'ts', tostring(ts))
  -- An idle bucket is full again after one period, so it may expire then.
  redis.call('PEXPIRE', key, period * 2 + math.max(0, frozen_until - now))
end

local user_tokens, user_ts
if #KEYS > 1 then
  user_tokens, user_ts = load(KEYS[2], user_capacity)
  if user_tokens < 1 then
    return {0, 'user', math.ceil((1 - user_tokens) * period / user_capacity), ''}
  end
end

local tokens, ts, frozen_until = load(KEYS[1], global_capacity)
local needed = math.max(1, global_capacity * reserve_percent / 100)
if frozen_until > now then
  -- The bucket is empty when the freeze ends and refills from there.
  return {0, 'global', frozen_until - now + math.ceil(needed * period / global_capacity), tostring(tokens)}
end
if tokens < needed then
  return {0, 'global', math.ceil((needed - tokens) * period / global_capacity), tostring(tokens)}
end

store(KEYS[1], tokens - 1, ts, frozen_until)
if #KEYS > 1 then
  store(KEYS[2], user_tokens - 1, user_ts, 0)
end
return {1, '', 0, tostring(tokens - 1)}
