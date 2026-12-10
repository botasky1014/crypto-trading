package com.cryptotrading.marketdata.push;

import com.cryptotrading.common.observability.metrics.MarketMetrics;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/**
 * {@code md_e2e_latency_seconds} (design.md 9.3): from Alpaca's time of a trade or order book to the moment the
 * message is handed to a browser connection, per symbol and channel type ({@code ticker}, {@code book}). Bars are not
 * measured: their time is the start of the bar, not when the data was produced.
 */
@Component
public class PushMetrics {

    private final MarketMetrics metrics;
    private final Clock clock;

    public PushMetrics(MeterRegistry meters, ObjectProvider<Clock> clock) {
        this.metrics = new MarketMetrics(meters);
        this.clock = clock.getIfAvailable(Clock::systemUTC);
    }

    void sent(Frame frame) {
        switch (frame.kind()) {
            case TICKER, BARS, BOOK, TRADES -> metrics.pushSent(PushHub.kind(frame));
            case USER, CONTROL -> {}
        }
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
        metrics.e2eLatency(symbol, channel, latency);
    }
}
