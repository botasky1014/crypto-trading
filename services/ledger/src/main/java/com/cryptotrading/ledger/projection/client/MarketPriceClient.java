package com.cryptotrading.ledger.projection.client;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/**
 * Last trade prices written by market-data: Redis Hash {@code md:last:{symbol}}, field {@code price} (design.md 5.4.7).
 * Every pair is quoted in USD, so an asset's price is the one of {@code <asset>/USD}.
 */
@Component
public class MarketPriceClient {

    private static final Logger log = LoggerFactory.getLogger(MarketPriceClient.class);

    static final String LAST_PREFIX = "md:last:";
    static final String LAST_PRICE = "price";
    static final String QUOTE = "/USD";

    private final StringRedisTemplate redis;

    public MarketPriceClient(StringRedisTemplate redis) {
        this.redis = redis;
    }

    /** USD price per asset (a handful of assets); assets without a known price are left out. */
    public Map<String, BigDecimal> lastPrices(Collection<String> assets) {
        Map<String, BigDecimal> result = new LinkedHashMap<>();
        for (String asset : assets) {
            Object price = redis.opsForHash().get(LAST_PREFIX + asset + QUOTE, LAST_PRICE);
            if (price == null) {
                continue;
            }
            try {
                result.put(asset, new BigDecimal(price.toString()));
            } catch (NumberFormatException e) {
                log.warn("Ignoring malformed last price of {}: {}", asset, price);
            }
        }
        return result;
    }
}
