package com.cryptotrading.gateway.filter;

import com.cryptotrading.gateway.config.EdgeProperties;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cloud.gateway.filter.ratelimit.RateLimiter;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * One token bucket per user across all routes, stored in Redis under {@code gw:rl:{<userId>}}
 * (design.md 6.3); the braces are a Redis Cluster hash tag that keeps both keys in one slot.
 *
 * <p>Uses Spring Cloud Gateway's Lua script (atomic refill and take). The rates are read on every
 * request from {@link EdgeProperties.RateLimit}, so changes in Nacos apply without a restart.
 *
 * <p>Like Spring Cloud Gateway's own limiter, it fails open: when Redis is unreachable the request
 * is allowed and a warning is logged, so a Redis outage does not take the API down.
 */
public class UserRateLimiter implements RateLimiter<Object> {

    public static final String KEY_PREFIX = "gw:rl:";
    public static final String REMAINING_HEADER = "X-RateLimit-Remaining";
    public static final String REPLENISH_RATE_HEADER = "X-RateLimit-Replenish-Rate";
    public static final String BURST_CAPACITY_HEADER = "X-RateLimit-Burst-Capacity";

    private static final Logger log = LoggerFactory.getLogger(UserRateLimiter.class);
    private static final String REQUESTED_TOKENS = "1";

    private final ReactiveStringRedisTemplate redis;
    private final RedisScript<List<Long>> script;
    private final EdgeProperties.RateLimit settings;

    public UserRateLimiter(
            ReactiveStringRedisTemplate redis, RedisScript<List<Long>> script, EdgeProperties.RateLimit settings) {
        this.redis = redis;
        this.script = script;
        this.settings = settings;
    }

    /** {@code [tokens key, timestamp key]} of a user's bucket. */
    public static List<String> keys(String userId) {
        String bucket = KEY_PREFIX + "{" + userId + "}";
        return List.of(bucket + ":tokens", bucket + ":timestamp");
    }

    @Override
    public Mono<Response> isAllowed(String routeId, String id) {
        int replenishRate = settings.getReplenishRate();
        long burstCapacity = settings.getBurstCapacity();
        // Script arguments: rate, capacity, now (empty = Redis TIME), requested tokens.
        List<String> args = List.of(String.valueOf(replenishRate), String.valueOf(burstCapacity), "", REQUESTED_TOKENS);
        return redis.execute(script, keys(id), args)
                .onErrorResume(error -> {
                    log.warn("Rate limiter unavailable, allowing the request: {}", error.toString());
                    return Flux.just(List.of(1L, -1L));
                })
                .reduce(new ArrayList<Long>(), (all, part) -> {
                    all.addAll(part);
                    return all;
                })
                .map(result -> {
                    boolean allowed = result.get(0) == 1L;
                    long remaining = result.get(1);
                    return new Response(
                            allowed,
                            Map.of(
                                    REMAINING_HEADER, String.valueOf(remaining),
                                    REPLENISH_RATE_HEADER, String.valueOf(replenishRate),
                                    BURST_CAPACITY_HEADER, String.valueOf(burstCapacity)));
                });
    }

    // No per-route configuration: one bucket per user, settings from EdgeProperties.

    @Override
    public Map<String, Object> getConfig() {
        return Map.of();
    }

    @Override
    public Class<Object> getConfigClass() {
        return Object.class;
    }

    @Override
    public Object newConfig() {
        return new Object();
    }
}
