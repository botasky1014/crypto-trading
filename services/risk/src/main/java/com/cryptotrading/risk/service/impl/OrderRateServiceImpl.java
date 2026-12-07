package com.cryptotrading.risk.service.impl;

import com.cryptotrading.risk.config.RedisKeys;
import com.cryptotrading.risk.service.OrderRateService;
import java.time.Duration;
import java.util.List;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Service;

/**
 * One counter per user and epoch minute ({@code risk:cnt:{userId}:{minute}}, design.md 6.3), incremented and read
 * together with the previous minute's counter in one script. Counters expire after 2 minutes.
 */
@Service
class OrderRateServiceImpl implements OrderRateService {

    private static final long MINUTE_MILLIS = Duration.ofMinutes(1).toMillis();
    private static final long TTL_SECONDS = Duration.ofMinutes(2).toSeconds();

    // KEYS[1] current minute, KEYS[2] previous minute; ARGV[1] TTL in seconds. Returns {current, previous}.
    @SuppressWarnings("rawtypes") // RedisScript needs the raw class of the multi-bulk reply.
    private static final RedisScript<List> SCRIPT = RedisScript.of("""
            local current = redis.call('INCR', KEYS[1])
            if current == 1 then redis.call('EXPIRE', KEYS[1], ARGV[1]) end
            local previous = tonumber(redis.call('GET', KEYS[2]) or '0')
            return {current, previous}
            """, List.class);

    private final StringRedisTemplate redis;

    OrderRateServiceImpl(StringRedisTemplate redis) {
        this.redis = redis;
    }

    @Override
    public long recordAndCount(String userId) {
        long now = System.currentTimeMillis();
        long minute = now / MINUTE_MILLIS;
        List<?> counts = redis.execute(
                SCRIPT,
                List.of(RedisKeys.orderCount(userId, minute), RedisKeys.orderCount(userId, minute - 1)),
                Long.toString(TTL_SECONDS));
        long current = ((Number) counts.get(0)).longValue();
        long previous = ((Number) counts.get(1)).longValue();
        return estimate(current, previous, now % MINUTE_MILLIS);
    }

    /** Sliding window: the previous minute counts with the share of it still inside the last 60 seconds. */
    static long estimate(long current, long previous, long millisIntoMinute) {
        return current + previous * (MINUTE_MILLIS - millisIntoMinute) / MINUTE_MILLIS;
    }
}
