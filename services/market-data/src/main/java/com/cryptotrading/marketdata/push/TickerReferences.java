package com.cryptotrading.marketdata.push;

import com.cryptotrading.marketdata.config.MarketDataProperties;
import com.cryptotrading.marketdata.config.RedisKeys;
import java.math.BigDecimal;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * The 24-hour reference price of each pair ({@code open24h} of {@code md:last:{symbol}}, kept by the Leader), read
 * periodically by every instance, so the ticker's change is computed against the price of each trade.
 */
@Component
public class TickerReferences {

    private static final Logger log = LoggerFactory.getLogger(TickerReferences.class);

    private final Map<String, BigDecimal> open24h = new ConcurrentHashMap<>();
    private final StringRedisTemplate redis;
    private final MarketDataProperties properties;

    public TickerReferences(StringRedisTemplate redis, MarketDataProperties properties) {
        this.redis = redis;
        this.properties = properties;
    }

    @Nullable
    BigDecimal open24h(String symbol) {
        return open24h.get(symbol);
    }

    @Scheduled(fixedDelayString = "${market-data.push.reference-refresh:10s}")
    public void refresh() {
        for (String symbol : properties.getSubscriptions()) {
            try {
                Object value = redis.opsForHash().get(RedisKeys.last(symbol), RedisKeys.LAST_OPEN_24H);
                if (value != null) {
                    open24h.put(symbol, new BigDecimal(value.toString()));
                }
            } catch (DataAccessException | NumberFormatException e) {
                log.warn("Could not read the 24-hour reference price of {}: {}", symbol, e.getMessage());
            }
        }
    }
}
