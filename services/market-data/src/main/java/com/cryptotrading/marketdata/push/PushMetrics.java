package com.cryptotrading.marketdata.push;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/**
 * {@code md_e2e_latency_seconds} (design.md 9.3): from Alpaca's time of a trade or order book to the moment the
 * message is handed to a browser connection, per symbol and channel type ({@code ticker}, {@code book}). Bars are not
 * measured: their time is the start of the bar, not when the data was produced.
 */
@Component
public class PushMetrics {

    private final Map<String, Timer> timers = new ConcurrentHashMap<>();
    private final MeterRegistry meters;
    private final Clock clock;

    public PushMetrics(MeterRegistry meters, ObjectProvider<Clock> clock) {
        this.meters = meters;
        this.clock = clock.getIfAvailable(Clock::systemUTC);
    }

    void sent(Frame frame) {
        Instant source = frame.sourceTime();
        String symbol = frame.symbol();
        if (source == null || symbol == null) {
            return;
        }
        if (frame.kind() != Frame.Kind.TICKER && frame.kind() != Frame.Kind.BOOK) {
            return;
        }
        Duration latency = Duration.between(source, clock.instant());
        if (latency.isNegative()) {
            latency = Duration.ZERO;
        }
        String channel = frame.kind().name().toLowerCase(Locale.ROOT);
        timers.computeIfAbsent(
                        symbol + "|" + channel,
                        key -> Timer.builder("md.e2e.latency")
                                .description("Alpaca time of the data to the push to a browser")
                                .tag("symbol", symbol)
                                .tag("channel", channel)
                                .publishPercentileHistogram()
                                .minimumExpectedValue(Duration.ofMillis(5))
                                .maximumExpectedValue(Duration.ofSeconds(30))
                                .register(meters))
                .record(latency);
    }
}
