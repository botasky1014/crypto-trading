package com.cryptotrading.order.service.impl;

import java.math.BigDecimal;
import java.util.Optional;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/** Prices that market-data's Leader keeps in Redis (design.md 6.3). */
@Component
class MarketPrices {

    private final StringRedisTemplate redis;

    MarketPrices(StringRedisTemplate redis) {
        this.redis = redis;
    }

    /**
     * The price a market buy by quantity is frozen at (design.md 5.4.3): the best ask ({@code md:book:{symbol}:asks},
     * member {@code <price>:<size>}); without an order book the last trade price ({@code md:last:{symbol}}).
     */
    Optional<BigDecimal> buyReference(String symbol) {
        Set<String> best = redis.opsForZSet().range("md:book:" + symbol + ":asks", 0, 0);
        BigDecimal ask = levelPrice(best);
        if (ask != null) {
            return Optional.of(ask);
        }
        String last = redis.<String, String>opsForHash().get("md:last:" + symbol, "price");
        return last == null || last.isBlank() ? Optional.empty() : Optional.of(new BigDecimal(last));
    }

    private static @Nullable BigDecimal levelPrice(@Nullable Set<String> members) {
        if (members == null || members.isEmpty()) {
            return null;
        }
        String member = members.iterator().next();
        int separator = member.indexOf(':');
        return separator > 0 ? new BigDecimal(member.substring(0, separator)) : null;
    }
}
