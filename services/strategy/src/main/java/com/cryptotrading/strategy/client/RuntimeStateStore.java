package com.cryptotrading.strategy.client;

import com.cryptotrading.strategy.config.StrategyProperties;
import com.cryptotrading.strategy.model.dto.RuntimeSnapshot;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

/**
 * Snapshots of running instances (design.md 5.7.2, 6.3): Redis Hash {@code strategy:state:{instanceId}} with fields
 * {@code owner}, {@code lastBarStart}, {@code state} and {@code updatedAt}. The owner field fences the writes: a
 * service instance that took an instance over claims it, and a former owner that still runs it (until its next
 * rebalance) can no longer write and stops.
 */
@Component
public class RuntimeStateStore {

    static final String PREFIX = "strategy:state:";

    /** Writes only while the snapshot has no owner or this owner. KEYS[1]; ARGV owner, state, updatedAt, lastBar, ttl. */
    private static final RedisScript<Long> SAVE = RedisScript.of("""
            local owner = redis.call('HGET', KEYS[1], 'owner')
            if owner and owner ~= ARGV[1] then
              return 0
            end
            redis.call('HSET', KEYS[1], 'owner', ARGV[1], 'state', ARGV[2], 'updatedAt', ARGV[3])
            if ARGV[4] ~= '' then
              redis.call('HSET', KEYS[1], 'lastBarStart', ARGV[4])
            end
            redis.call('EXPIRE', KEYS[1], ARGV[5])
            return 1
            """, Long.class);

    private final StringRedisTemplate redis;
    private final StrategyProperties properties;

    public RuntimeStateStore(StringRedisTemplate redis, StrategyProperties properties) {
        this.redis = redis;
        this.properties = properties;
    }

    /** The instance's snapshot; null when it never ran (or the snapshot expired). */
    public @Nullable RuntimeSnapshot load(long instanceId) {
        Map<Object, Object> fields = redis.opsForHash().entries(key(instanceId));
        Object state = fields.get("state");
        Object owner = fields.get("owner");
        Object updatedAt = fields.get("updatedAt");
        if (state == null || owner == null || updatedAt == null) {
            return null;
        }
        Object lastBar = fields.get("lastBarStart");
        return new RuntimeSnapshot(
                owner.toString(),
                lastBar == null ? null : Instant.parse(lastBar.toString()),
                state.toString(),
                Instant.parse(updatedAt.toString()));
    }

    /** Makes {@code owner} the only writer (taking the instance over); keeps the rest of the snapshot. */
    public void claim(long instanceId, String owner) {
        redis.opsForHash().put(key(instanceId), "owner", owner);
        redis.expire(key(instanceId), properties.getRuntime().getSnapshotTtl());
    }

    /** Writes the snapshot; false when another service instance has claimed the instance since. */
    public boolean save(long instanceId, String owner, @Nullable Instant lastBarStart, String state, Instant now) {
        Long written = redis.execute(
                SAVE,
                List.of(key(instanceId)),
                owner,
                state,
                now.toString(),
                lastBarStart == null ? "" : lastBarStart.toString(),
                Long.toString(properties.getRuntime().getSnapshotTtl().toSeconds()));
        return written != null && written == 1L;
    }

    static String key(long instanceId) {
        return PREFIX + instanceId;
    }
}
