package com.cryptotrading.marketdata.stream;

import com.cryptotrading.marketdata.config.RedisKeys;
import com.cryptotrading.marketdata.service.BarService;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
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
 * Last trade price per symbol in Redis {@code md:last:{symbol}} (design.md 6.3), with the 24-hour change
 * against the close of the minute bar 24 hours earlier (P3-T07). The stream thread only records the price in memory; a scheduled flush writes the symbols that
 * changed, so a burst of trades costs one Redis write per symbol and flush.
 */
@Component
public class LastPriceWriter {

    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

    private static final Logger log = LoggerFactory.getLogger(LastPriceWriter.class);

    /** Last trade per symbol not written yet. */
    private final Map<String, LastPrice> pending = new ConcurrentHashMap<>();

    /** Reference price per symbol and the minute it was looked up for (one query per symbol and minute). */
    private final Map<String, Reference> references = new ConcurrentHashMap<>();

    private final StringRedisTemplate redis;
    private final BarService bars;

    public LastPriceWriter(StringRedisTemplate redis, BarService bars) {
        this.redis = redis;
        this.bars = bars;
    }

    private record Reference(Instant minute, BigDecimal price) {}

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
                redis.opsForHash().putAll(RedisKeys.last(symbol), fields(symbol, last));
            } catch (DataAccessException e) {
                // Put it back unless a newer one arrived meanwhile; the next flush tries again.
                pending.putIfAbsent(symbol, last);
                log.warn("Could not write the last price of {}: {}", symbol, e.getMessage());
                return;
            }
        }
    }

    /** Price and time, plus the 24-hour change when a reference price is known (design.md 6.3). */
    private Map<String, String> fields(String symbol, LastPrice last) {
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put(RedisKeys.LAST_PRICE, last.price().toPlainString());
        fields.put(RedisKeys.LAST_TIME, last.time().toString());
        BigDecimal reference = reference(symbol, last.time());
        if (reference != null && reference.signum() != 0) {
            BigDecimal change = last.price().subtract(reference);
            fields.put(RedisKeys.LAST_OPEN_24H, reference.stripTrailingZeros().toPlainString());
            fields.put(RedisKeys.LAST_CHANGE_24H, change.stripTrailingZeros().toPlainString());
            fields.put(
                    RedisKeys.LAST_CHANGE_PERCENT_24H,
                    change.multiply(HUNDRED)
                            .divide(reference, 4, RoundingMode.HALF_EVEN)
                            .toPlainString());
        }
        return fields;
    }

    private @Nullable BigDecimal reference(String symbol, Instant at) {
        Instant minute = at.truncatedTo(ChronoUnit.MINUTES);
        Reference cached = references.get(symbol);
        if (cached == null || !cached.minute().equals(minute)) {
            try {
                BigDecimal price = bars.referencePrice24h(symbol, at).orElse(null);
                if (price == null) {
                    // No history yet (e.g. right after the first start): ask again at the next flush.
                    return null;
                }
                cached = new Reference(minute, price);
                references.put(symbol, cached);
            } catch (DataAccessException e) {
                log.warn("Could not read the 24-hour reference price of {}: {}", symbol, e.getMessage());
                return cached == null ? null : cached.price();
            }
        }
        return cached.price();
    }

    /** Drops what was not written yet (no longer leader). */
    void clear() {
        pending.clear();
    }
}
