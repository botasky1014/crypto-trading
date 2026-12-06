package com.cryptotrading.marketdata.service;

import com.cryptotrading.events.marketdata.Bar;
import com.cryptotrading.marketdata.model.dto.BarResponse;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

/** Bars: storage of md.bars.1m / md.bars.agg, history queries, 24-hour reference price (design.md 5.2.1, P3-T07). */
public interface BarService {

    /** Stores a minute bar (idempotent: the same minute again replaces it). Other timeframes are ignored. */
    void storeMinuteBar(Bar bar);

    /** Stores the current state of a 5m / 15m / 1h bar. Other timeframes are ignored. */
    void storeAggregatedBar(Bar bar);

    /**
     * Bars of a pair, oldest first.
     *
     * @param pathSymbol pair in path format, e.g. {@code BTC-USD}
     * @param timeframe 1m, 5m, 15m, 1h or 1d
     * @param from start of the range (inclusive); default {@code to - limit bars}
     * @param to end of the range (exclusive); default now
     * @param limit at most this many bars, the latest ones of the range; default 500, at most 1500
     */
    List<BarResponse> history(
            String pathSymbol, String timeframe, @Nullable Instant from, @Nullable Instant to, @Nullable Integer limit);

    /**
     * Reference price for the 24-hour change at {@code at}: close of the last minute bar that started 24 hours
     * before or earlier; with less history, the open of the first bar after that moment.
     */
    Optional<BigDecimal> referencePrice24h(String symbol, Instant at);
}
