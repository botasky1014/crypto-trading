package com.cryptotrading.marketdata.stream;

import com.cryptotrading.marketdata.config.RedisKeys;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

/**
 * {@code md:bars:last-ts:{symbol}} (design.md 6.3): start of the newest minute bar the Leader sent. The next
 * Leader backfills from there (design.md 5.2.2). Only moves forward: the backfill sends older bars while the live
 * stream sends newer ones.
 */
@Component
public class LastBarTimes {

    /** Minute starts are written as ISO-8601 without fraction (e.g. 2026-12-07T10:15:00Z): text order = time order. */
    private static final RedisScript<Long> SET_IF_LATER = new DefaultRedisScript<>("""
            local current = redis.call('GET', KEYS[1])
            if (not current) or current < ARGV[1] then
              redis.call('SET', KEYS[1], ARGV[1])
              return 1
            end
            return 0
            """, Long.class);

    private final StringRedisTemplate redis;

    public LastBarTimes(StringRedisTemplate redis) {
        this.redis = redis;
    }

    public Optional<Instant> get(String symbol) {
        String value = redis.opsForValue().get(RedisKeys.barsLastTs(symbol));
        return Optional.ofNullable(value).map(Instant::parse);
    }

    /** Records {@code start} unless a later bar was recorded already. */
    public void advance(String symbol, Instant start) {
        redis.execute(SET_IF_LATER, List.of(RedisKeys.barsLastTs(symbol)), start.toString());
    }
}
