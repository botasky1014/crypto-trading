package com.cryptotrading.strategy.model.enums;

import com.cryptotrading.events.marketdata.Timeframe;
import java.time.Duration;
import java.util.Arrays;
import java.util.Optional;

/**
 * Bar lengths a strategy can read (design.md 6.2). 1m bars arrive on {@code md.bars.1m}, 5m / 15m / 1h on
 * {@code md.bars.agg}; daily bars are not on Kafka (a continuous aggregate of market-data's database), so a runner
 * reads them from market-data's history once a day ends.
 */
public enum BarTimeframe {
    M1("1m", Duration.ofMinutes(1), true),
    M5("5m", Duration.ofMinutes(5), true),
    M15("15m", Duration.ofMinutes(15), true),
    H1("1h", Duration.ofHours(1), true),
    D1("1d", Duration.ofDays(1), false);

    private final String code;
    private final Duration length;
    private final boolean live;

    BarTimeframe(String code, Duration length, boolean live) {
        this.code = code;
        this.length = length;
        this.live = live;
    }

    /** Code of the API and of the parameters, e.g. {@code 5m}. */
    public String code() {
        return code;
    }

    public Duration length() {
        return length;
    }

    /** Whether the bars arrive on Kafka; otherwise they are read from market-data's history. */
    public boolean live() {
        return live;
    }

    public static Optional<BarTimeframe> fromCode(String code) {
        return Arrays.stream(values()).filter(t -> t.code.equals(code)).findFirst();
    }

    public static BarTimeframe fromEvent(Timeframe timeframe) {
        return valueOf(timeframe.name());
    }
}
