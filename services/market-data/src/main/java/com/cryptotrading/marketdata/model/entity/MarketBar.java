package com.cryptotrading.marketdata.model.entity;

import java.math.BigDecimal;
import java.time.Instant;
import lombok.Getter;
import lombok.Setter;
import org.jspecify.annotations.Nullable;

/**
 * One bar of {@code bar_1m}, {@code bar_agg} or {@code bar_1d} (time-series rows without audit columns, design.md
 * 6.1). Fields are nullable only because MyBatis creates the object before filling it.
 */
@Getter
@Setter
public class MarketBar {

    /** Alpaca format, e.g. {@code BTC/USD}. */
    private @Nullable String symbol;

    /** {@code BarTimeframe} code: 1m, 5m, 15m, 1h, 1d. */
    private @Nullable String timeframe;

    /** Start of the bar (inclusive). */
    private @Nullable Instant startTime;

    private @Nullable BigDecimal open;
    private @Nullable BigDecimal high;
    private @Nullable BigDecimal low;
    private @Nullable BigDecimal close;
    private @Nullable BigDecimal volume;
    private @Nullable BigDecimal vwap;
    private @Nullable Long tradeCount;
}
