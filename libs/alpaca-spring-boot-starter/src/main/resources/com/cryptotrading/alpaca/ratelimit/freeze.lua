-- Alpaca answered 429 (design.md 5.6): empty the global bucket and keep it closed for a while.
-- Refilling starts only when the freeze ends. A later 429 extends the freeze.
--
-- KEYS[1]  global bucket
-- ARGV[1]  freeze in ms
-- ARGV[2]  refill period in ms (for the expiry)

local time = redis.call('TIME')
local now = tonumber(time[1]) * 1000 + math.floor(tonumber(time[2]) / 1000)
local frozen_until = now + tonumber(ARGV[1])

redis.call('HSET', KEYS[1], 'tokens', '0', 'ts', tostring(frozen_until), 'frozen_until', tostring(frozen_until))
redis.call('PEXPIRE', KEYS[1], tonumber(ARGV[1]) + tonumber(ARGV[2]) * 2)
return frozen_until
