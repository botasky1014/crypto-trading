package com.cryptotrading.ledger.projection.client;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.RedisOperations;
import org.springframework.data.redis.core.SessionCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/**
 * Redis Hash {@code pf:summary:{userId}} (10 s, design.md 5.4.7 / 6.3), read by risk R06 / R07 (P7-T02). Fields:
 * {@value #INITIAL_FUNDS} (USD allocated since the last reset), {@value #EQUITY}, {@value #REALIZED_PNL_TODAY}, {@value #DAY} (the UTC day of that profit), {@value #AS_OF}, and per
 * held asset {@code value:<ASSET>} (USD) and {@code share:<ASSET>} (0–1). Written when the summary is computed, removed
 * when an event changes the user's positions. Redis errors are logged, never thrown: the cache is optional.
 */
@Component
public class PortfolioSummaryCache {

    private static final Logger log = LoggerFactory.getLogger(PortfolioSummaryCache.class);

    public static final String PREFIX = "pf:summary:";
    public static final Duration TTL = Duration.ofSeconds(10);
    public static final String INITIAL_FUNDS = "initialFunds";
    public static final String EQUITY = "equity";
    public static final String REALIZED_PNL_TODAY = "realizedPnlToday";
    public static final String DAY = "day";
    public static final String AS_OF = "asOf";
    public static final String VALUE_PREFIX = "value:";
    public static final String SHARE_PREFIX = "share:";

    private final StringRedisTemplate redis;

    public PortfolioSummaryCache(StringRedisTemplate redis) {
        this.redis = redis;
    }

    /** Replaces the user's summary. */
    public void put(String userId, Map<String, String> fields) {
        String key = PREFIX + userId;
        try {
            // MULTI / EXEC: risk never reads a half-written summary.
            redis.execute(new SessionCallback<List<Object>>() {
                @Override
                @SuppressWarnings("unchecked") // the template's operations are typed <String, String>
                public <K, V> List<Object> execute(RedisOperations<K, V> operations) {
                    RedisOperations<String, String> ops = (RedisOperations<String, String>) operations;
                    ops.multi();
                    ops.delete(key);
                    ops.opsForHash().putAll(key, fields);
                    ops.expire(key, TTL);
                    return ops.exec();
                }
            });
        } catch (RuntimeException e) {
            log.warn("Writing {} failed: {}", key, e.toString());
        }
    }

    public void evict(String userId) {
        try {
            redis.delete(PREFIX + userId);
        } catch (RuntimeException e) {
            log.warn("Removing {}{} failed: {}", PREFIX, userId, e.toString());
        }
    }
}
