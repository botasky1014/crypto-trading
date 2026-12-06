package com.cryptotrading.marketdata.model.enums;

import com.cryptotrading.events.marketdata.Timeframe;
import java.time.Duration;
import java.util.Arrays;
import java.util.Optional;

/**
 * Bar lengths (design.md 7.1 {@code tf}). {@link #code()} is the value of the API parameter and of column {@code
 * bar_agg.timeframe}.
 */
public enum BarTimeframe {
    M1("1m", Duration.ofMinutes(1), Timeframe.M1),
    M5("5m", Duration.ofMinutes(5), Timeframe.M5),
    M15("15m", Duration.ofMinutes(15), Timeframe.M15),
    H1("1h", Duration.ofHours(1), Timeframe.H1),
    D1("1d", Duration.ofDays(1), Timeframe.D1);

    private final String code;
    private final Duration length;
    private final Timeframe event;

    BarTimeframe(String code, Duration length, Timeframe event) {
        this.code = code;
        this.length = length;
        this.event = event;
    }

    public String code() {
        return code;
    }

    public Duration length() {
        return length;
    }

    /** The timeframe of the Avro {@code Bar} event. */
    public Timeframe event() {
        return event;
    }

    public static Optional<BarTimeframe> fromCode(String code) {
        return Arrays.stream(values()).filter(tf -> tf.code.equals(code)).findFirst();
    }

    public static BarTimeframe fromEvent(Timeframe timeframe) {
        return Arrays.stream(values())
                .filter(tf -> tf.event == timeframe)
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Unknown timeframe " + timeframe));
    }
}
