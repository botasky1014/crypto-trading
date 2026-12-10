package com.cryptotrading.alpaca.ratelimit;

import com.cryptotrading.alpaca.AlpacaMetrics;
import com.cryptotrading.alpaca.config.AlpacaProperties;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;

/**
 * {@link AlpacaRateLimiter} on Redis: one Lua script checks and charges both buckets atomically, so the
 * buckets are exact across instances. The settings are read on every call, so changes refreshed from
 * Nacos apply at once. Redis errors are passed on: callers retry later (e.g. the outbox).
 */
public class RedisAlpacaRateLimiter implements AlpacaRateLimiter {

    public static final String GLOBAL_KEY = "alpaca:rl:global";
    public static final String USER_KEY_PREFIX = "alpaca:rl:user:";

    private static final Logger log = LoggerFactory.getLogger(RedisAlpacaRateLimiter.class);

    @SuppressWarnings("rawtypes") // a script returning a Redis array is typed as a raw List
    private static final RedisScript<List> ACQUIRE =
            RedisScript.of(new ClassPathResource("com/cryptotrading/alpaca/ratelimit/acquire.lua"), List.class);

    private static final RedisScript<Long> FREEZE =
            RedisScript.of(new ClassPathResource("com/cryptotrading/alpaca/ratelimit/freeze.lua"), Long.class);

    private final StringRedisTemplate redis;
    private final AlpacaProperties properties;
    private final @Nullable MeterRegistry meterRegistry;
    private final Map<String, Counter> rejected = new ConcurrentHashMap<>();

    public RedisAlpacaRateLimiter(
            StringRedisTemplate redis, AlpacaProperties properties, @Nullable MeterRegistry meterRegistry) {
        this.redis = redis;
        this.properties = properties;
        this.meterRegistry = meterRegistry;
        // Every rejection series exists at 0 from the start (design.md 9.3, P8-T04); user buckets only take orders.
        for (RateLimitPriority priority : RateLimitPriority.values()) {
            rejectionCounter(RateLimitBucket.GLOBAL, priority);
        }
        rejectionCounter(RateLimitBucket.USER, RateLimitPriority.ORDER);
    }

    @Override
    public RateLimitDecision tryAcquireUserOrder(String userId) {
        if (userId.isBlank()) {
            throw new IllegalArgumentException("userId must not be blank");
        }
        return acquire(List.of(GLOBAL_KEY, USER_KEY_PREFIX + userId), RateLimitPriority.ORDER);
    }

    @Override
    public RateLimitDecision tryAcquire(RateLimitPriority priority) {
        return acquire(List.of(GLOBAL_KEY), priority);
    }

    @Override
    public void onRateLimited() {
        AlpacaProperties.RateLimit settings = properties.getRateLimit();
        Duration freeze = settings.getFreezeAfterRateLimited();
        redis.execute(
                FREEZE,
                List.of(GLOBAL_KEY),
                Long.toString(freeze.toMillis()),
                Long.toString(settings.getRefillPeriod().toMillis()));
        log.warn("Alpaca answered 429: global bucket emptied and closed for {}", freeze);
    }

    private RateLimitDecision acquire(List<String> keys, RateLimitPriority priority) {
        AlpacaProperties.RateLimit settings = properties.getRateLimit();
        List<?> result = redis.execute(
                ACQUIRE,
                keys,
                Integer.toString(settings.getGlobalCapacity()),
                Integer.toString(settings.getUserCapacity()),
                Long.toString(settings.getRefillPeriod().toMillis()),
                Integer.toString(minRemainingPercent(priority, settings)));
        if (result == null || result.size() < 3) {
            throw new IllegalStateException("Unexpected rate limit script result: " + result);
        }
        if (((Number) result.get(0)).longValue() == 1) {
            return RateLimitDecision.ALLOWED;
        }
        RateLimitBucket bucket = "user".equals(result.get(1)) ? RateLimitBucket.USER : RateLimitBucket.GLOBAL;
        Duration retryAfter = Duration.ofMillis(((Number) result.get(2)).longValue());
        countRejection(bucket, priority);
        log.debug("Alpaca call rejected by the {} bucket ({}), retry in {}", bucket.tag(), priority.tag(), retryAfter);
        return RateLimitDecision.rejected(bucket, retryAfter);
    }

    private static int minRemainingPercent(RateLimitPriority priority, AlpacaProperties.RateLimit settings) {
        return switch (priority) {
            case ORDER -> 0;
            case SYSTEM_QUERY -> settings.getSystemQueryMinRemainingPercent();
            case BACKGROUND -> settings.getBackgroundMinRemainingPercent();
        };
    }

    private void countRejection(RateLimitBucket bucket, RateLimitPriority priority) {
        Counter counter = rejectionCounter(bucket, priority);
        if (counter != null) {
            counter.increment();
        }
    }

    private @Nullable Counter rejectionCounter(RateLimitBucket bucket, RateLimitPriority priority) {
        MeterRegistry registry = meterRegistry;
        if (registry == null) {
            return null;
        }
        return rejected.computeIfAbsent(
                bucket.tag() + "/" + priority.tag(),
                key -> Counter.builder(AlpacaMetrics.RATE_LIMIT_REJECTED)
                        .description("Alpaca calls rejected by the token buckets (design.md 5.6)")
                        .tag(AlpacaMetrics.TAG_BUCKET, bucket.tag())
                        .tag(AlpacaMetrics.TAG_PRIORITY, priority.tag())
                        .register(registry));
    }
}
