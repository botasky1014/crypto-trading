package com.cryptotrading.marketdata.aggregation;

import com.cryptotrading.events.marketdata.Bar;
import com.cryptotrading.events.marketdata.Timeframe;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.Collections;
import java.util.Map;
import java.util.NavigableMap;
import java.util.TreeMap;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * State of one aggregated bar (5m / 15m / 1h) in Kafka Streams: the minute bars of its window, by minute. A minute
 * that arrives again (live and backfilled, or a redelivery) replaces itself instead of being counted twice, and
 * minutes may arrive in any order. The aggregated bar is computed from the minutes like {@code bar_1d} in SQL:
 * open of the first minute, close of the last, highest high, lowest low, summed volume and trade count, VWAP
 * weighted by volume over the minutes that have one.
 */
public final class BarWindow {

    /** One minute bar. */
    public record Minute(
            BigDecimal open,
            BigDecimal high,
            BigDecimal low,
            BigDecimal close,
            BigDecimal volume,
            @Nullable BigDecimal vwap,
            @Nullable Long tradeCount) {}

    private final TreeMap<Long, Minute> minutes;

    public BarWindow() {
        this.minutes = new TreeMap<>();
    }

    BarWindow(Map<Long, Minute> minutes) {
        this.minutes = new TreeMap<>(minutes);
    }

    /** Adds or replaces the minute of {@code bar}. */
    public BarWindow add(Bar bar) {
        minutes.put(
                bar.getStartTime().toEpochMilli(),
                new Minute(
                        bar.getOpen(),
                        bar.getHigh(),
                        bar.getLow(),
                        bar.getClose(),
                        bar.getVolume(),
                        bar.getVwap(),
                        bar.getTradeCount()));
        return this;
    }

    /** Minutes by start (epoch milliseconds), oldest first. */
    public NavigableMap<Long, Minute> minutes() {
        return Collections.unmodifiableNavigableMap(minutes);
    }

    /** The aggregated bar of this window. */
    public Bar toBar(String symbol, Timeframe timeframe, Instant windowStart, Instant occurredAt, String producer) {
        if (minutes.isEmpty()) {
            throw new IllegalStateException("Empty bar window " + symbol + " " + timeframe + " " + windowStart);
        }
        Minute first = minutes.firstEntry().getValue();
        Minute last = minutes.lastEntry().getValue();
        BigDecimal high = first.high();
        BigDecimal low = first.low();
        BigDecimal volume = BigDecimal.ZERO;
        BigDecimal weighted = BigDecimal.ZERO;
        BigDecimal weightedVolume = BigDecimal.ZERO;
        Long tradeCount = null;
        for (Map.Entry<Long, Minute> entry : minutes.entrySet()) {
            Minute minute = entry.getValue();
            high = high.max(minute.high());
            low = low.min(minute.low());
            volume = volume.add(minute.volume());
            if (minute.vwap() != null) {
                weighted = weighted.add(minute.vwap().multiply(minute.volume()));
                weightedVolume = weightedVolume.add(minute.volume());
            }
            if (minute.tradeCount() != null) {
                tradeCount = (tradeCount == null ? 0 : tradeCount) + minute.tradeCount();
            }
        }
        return Bar.newBuilder()
                .setEventId(UUID.randomUUID())
                .setOccurredAt(occurredAt)
                .setProducer(producer)
                .setSymbol(symbol)
                .setTimeframe(timeframe)
                .setStartTime(windowStart)
                .setOpen(first.open())
                .setHigh(high)
                .setLow(low)
                .setClose(last.close())
                .setVolume(volume)
                .setVwap(
                        weightedVolume.signum() == 0
                                ? null
                                : weighted.divide(weightedVolume, 18, RoundingMode.HALF_EVEN))
                .setTradeCount(tradeCount)
                .build();
    }
}
