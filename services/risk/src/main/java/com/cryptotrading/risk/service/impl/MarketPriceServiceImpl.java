package com.cryptotrading.risk.service.impl;

import com.cryptotrading.risk.config.RedisKeys;
import com.cryptotrading.risk.model.enums.OrderSide;
import com.cryptotrading.risk.service.MarketPriceService;
import java.math.BigDecimal;
import java.util.Optional;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

/** Reads the last price and the best order book level that market-data's Leader keeps in Redis. */
@Service
class MarketPriceServiceImpl implements MarketPriceService {

    private final StringRedisTemplate redis;

    MarketPriceServiceImpl(StringRedisTemplate redis) {
        this.redis = redis;
    }

    @Override
    public Optional<BigDecimal> referencePrice(String symbol, OrderSide side) {
        String last = redis.<String, String>opsForHash().get(RedisKeys.last(symbol), RedisKeys.LAST_PRICE);
        if (last != null && !last.isBlank()) {
            return Optional.of(new BigDecimal(last));
        }
        // A buy would take the lowest ask, a sell the highest bid.
        Set<String> best = side == OrderSide.BUY
                ? redis.opsForZSet().range(RedisKeys.bookAsks(symbol), 0, 0)
                : redis.opsForZSet().reverseRange(RedisKeys.bookBids(symbol), 0, 0);
        return Optional.ofNullable(levelPrice(best));
    }

    /** Member format {@code <price>:<size>}: the score only orders the levels, the member holds the exact price. */
    private static @Nullable BigDecimal levelPrice(@Nullable Set<String> members) {
        if (members == null || members.isEmpty()) {
            return null;
        }
        String member = members.iterator().next();
        int separator = member.indexOf(':');
        return separator > 0 ? new BigDecimal(member.substring(0, separator)) : null;
    }
}
