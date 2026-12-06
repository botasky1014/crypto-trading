package com.cryptotrading.marketdata.stream;

import com.cryptotrading.marketdata.config.RedisKeys;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Last trade price per symbol in Redis {@code md:last:{symbol}} (design.md 6.3; the 24-hour change follows in
 * P3-T07). The stream thread only records the price in memory; a scheduled flush writes the symbols that
 * changed, so a burst of trades costs one Redis write per symbol and flush.
 */
@Component
public class LastPriceWriter {

    private static final Logger log = LoggerFactory.getLogger(LastPriceWriter.class);

    /** Last trade per symbol not written yet. */
    private final Map<String, LastPrice> pending = new ConcurrentHashMap<>();

    private final StringRedisTemplate redis;

    public LastPriceWriter(StringRedisTemplate redis) {
        this.redis = redis;
    }

    record LastPrice(BigDecimal price, Instant time) {}

    /** Called on the stream thread; keeps the newest trade of the symbol. */
    void record(String symbol, BigDecimal price, Instant time) {
        pending.merge(
                symbol,
                new LastPrice(price, time),
                (older, newer) -> newer.time().isBefore(older.time()) ? older : newer);
    }

    @Scheduled(fixedDelayString = "${market-data.stream.last-price-flush:250ms}")
    public void flush() {
        for (String symbol : List.copyOf(pending.keySet())) {
            LastPrice last = pending.remove(symbol);
            if (last == null) {
                continue;
            }
            try {
                redis.opsForHash()
                        .putAll(
                                RedisKeys.last(symbol),
                                Map.of(
                                        RedisKeys.LAST_PRICE, last.price().toPlainString(),
                                        RedisKeys.LAST_TIME, last.time().toString()));
            } catch (DataAccessException e) {
                // Put it back unless a newer one arrived meanwhile; the next flush tries again.
                pending.putIfAbsent(symbol, last);
                log.warn("Could not write the last price of {}: {}", symbol, e.getMessage());
                return;
            }
        }
    }

    /** Drops what was not written yet (no longer leader). */
    void clear() {
        pending.clear();
    }
}
