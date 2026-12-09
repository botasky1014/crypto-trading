package com.cryptotrading.strategy.client;

import com.cryptotrading.strategy.config.StrategyProperties;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import org.springframework.data.redis.core.Cursor;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/**
 * Leases of the strategy service instances (design.md 5.7.2, 6.3): Redis {@code strategy:instances:{memberId}} with a
 * TTL, renewed at every rebalance. A service instance that stops renewing drops out once its lease expires, and the
 * others take over its strategy instances.
 */
@Component
public class MemberLeases {

    static final String PREFIX = "strategy:instances:";

    private final String self = UUID.randomUUID().toString();
    private final StringRedisTemplate redis;
    private final StrategyProperties properties;

    public MemberLeases(StringRedisTemplate redis, StrategyProperties properties) {
        this.redis = redis;
        this.properties = properties;
    }

    /** Id of this service instance (new on every start). */
    public String self() {
        return self;
    }

    /** Registers or renews this instance's lease. */
    public void renew() {
        redis.opsForValue()
                .set(
                        PREFIX + self,
                        ProcessHandle.current().pid() + "",
                        properties.getRuntime().getLeaseTtl());
    }

    /** The service instances with a live lease, this one included, sorted. */
    public Set<String> members() {
        Set<String> members = new TreeSet<>();
        members.add(self);
        try (Cursor<String> keys = redis.scan(
                ScanOptions.scanOptions().match(PREFIX + "*").count(100).build())) {
            keys.forEachRemaining(key -> members.add(key.substring(PREFIX.length())));
        }
        return members;
    }

    /** Gives the lease up (orderly shutdown): the others take over at their next rebalance. */
    public void leave() {
        redis.delete(PREFIX + self);
    }
}
