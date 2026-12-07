package com.cryptotrading.marketdata.push;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;

class PushMetricsTest {

    static final Instant NOW = Instant.parse("2026-12-07T01:00:00Z");

    final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    final PushMetrics metrics;

    PushMetricsTest() {
        StaticListableBeanFactory beans = new StaticListableBeanFactory();
        beans.addBean("clock", Clock.fixed(NOW, ZoneOffset.UTC));
        metrics = new PushMetrics(meters, beans.getBeanProvider(Clock.class));
    }

    @Test
    void measuresFromAlpacaTimeToSendingPerSymbolAndChannel() {
        metrics.sent(new Frame("ticker:BTC/USD", "{}", Frame.Kind.TICKER, "BTC/USD", NOW.minusMillis(120)));
        metrics.sent(new Frame("book:BTC/USD", "{}", Frame.Kind.BOOK, "BTC/USD", NOW.minusMillis(40)));

        Timer ticker = meters.get("md.e2e.latency")
                .tags("symbol", "BTC/USD", "channel", "ticker")
                .timer();
        assertThat(ticker.count()).isEqualTo(1);
        assertThat(ticker.totalTime(TimeUnit.MILLISECONDS)).isEqualTo(120);
        assertThat(meters.get("md.e2e.latency").tags("channel", "book").timer().count())
                .isEqualTo(1);
    }

    @Test
    void ignoresBarsRepliesAndCachedValues() {
        metrics.sent(new Frame("bars:BTC/USD:1m", "{}", Frame.Kind.BARS, "BTC/USD", NOW));
        metrics.sent(Frame.control("pong", "{}"));
        metrics.sent(new Frame("ticker:BTC/USD", "{}", Frame.Kind.TICKER, "BTC/USD", NOW).unmeasured());

        assertThat(meters.find("md.e2e.latency").timers()).isEmpty();
    }
}
