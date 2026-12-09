package com.cryptotrading.account.client;

import com.cryptotrading.account.model.dto.AssetSellRules;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The Redis keys of the self-service reset (design.md 6.3, P6-T07): the reset interval lock, the trading status that
 * order checks (P6-T06), the asset rules market-data writes, and the user's push channel.
 */
@Component
public class ResetRedisClient {

    static final String LOCK_PREFIX = "account:reset-lock:";
    static final String STATUS_PREFIX = "account:status:";
    static final String RESETTING = "RESETTING";
    /** Hash written by market-data: symbol -> AssetResponse JSON. */
    static final String ASSETS = "md:assets";

    static final String USER_CHANNEL_PREFIX = "push:user:";
    static final String RESET_DONE = "{\"ch\":\"user:notice\",\"data\":{\"type\":\"RESET_DONE\"}}";

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final StringRedisTemplate redis;

    public ResetRedisClient(StringRedisTemplate redis) {
        this.redis = redis;
    }

    /** Takes the reset lock for the interval; false when the user reset less than the interval ago. */
    public boolean tryLock(String userId, Duration interval) {
        return Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(LOCK_PREFIX + userId, RESETTING, interval));
    }

    /** How long the lock still holds; empty when there is none. */
    public Optional<Duration> lockRemaining(String userId) {
        Long seconds = redis.getExpire(LOCK_PREFIX + userId);
        return seconds == null || seconds < 0 ? Optional.empty() : Optional.of(Duration.ofSeconds(seconds));
    }

    /** Gives the lock back (the reset could not be started). */
    public void unlock(String userId) {
        redis.delete(LOCK_PREFIX + userId);
    }

    /** order rejects the user's own orders from now on (P6-T06). */
    public void markResetting(String userId) {
        redis.opsForValue().set(STATUS_PREFIX + userId, RESETTING);
    }

    public void clearResetting(String userId) {
        redis.delete(STATUS_PREFIX + userId);
    }

    /** {@code user:notice} RESET_DONE to the user's browser sessions (design.md 7.3, through market-data). */
    public void notifyResetDone(String userId) {
        redis.convertAndSend(USER_CHANNEL_PREFIX + userId, RESET_DONE);
    }

    /** The trading rules of a pair as market-data stored them; empty when unknown. */
    public Optional<AssetSellRules> sellRules(String symbol) {
        Object json = redis.opsForHash().get(ASSETS, symbol);
        if (json == null) {
            return Optional.empty();
        }
        JsonNode node = JSON.readTree(json.toString());
        BigDecimal minOrderSize = decimal(node.get("minOrderSize"));
        BigDecimal qtyIncrement = decimal(node.get("qtyIncrement"));
        if (minOrderSize == null
                || qtyIncrement == null
                || !"ACTIVE".equals(node.path("status").asString(""))) {
            return Optional.empty();
        }
        return Optional.of(new AssetSellRules(symbol, minOrderSize, qtyIncrement));
    }

    private static @Nullable BigDecimal decimal(@Nullable JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        // Numbers or strings (market-data writes BigDecimal as a string).
        return new BigDecimal(node.asString());
    }
}
