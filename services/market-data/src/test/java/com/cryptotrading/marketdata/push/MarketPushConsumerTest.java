package com.cryptotrading.marketdata.push;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;

import com.cryptotrading.events.marketdata.Bar;
import com.cryptotrading.events.marketdata.Timeframe;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class MarketPushConsumerTest {

    static final Instant MINUTE = Instant.parse("2026-12-07T01:05:00Z");

    final PushHub hub = new PushHub(mock(UserChannelRelay.class), new SimpleMeterRegistry());
    final TickerReferences references = mock(TickerReferences.class);
    final MarketPushConsumer consumer =
            new MarketPushConsumer(hub, new PushFrames(JsonMapper.builder().build()), references);
    final PushSession session = new PushSession("s", "u", PushSessionTest.SETTINGS, status -> {});

    static Bar bar(Instant start, String close) {
        BigDecimal price = new BigDecimal(close).setScale(18);
        return Bar.newBuilder()
                .setEventId(UUID.randomUUID())
                .setOccurredAt(start)
                .setProducer("market-data")
                .setSymbol("BTC/USD")
                .setTimeframe(Timeframe.M1)
                .setStartTime(start)
                .setOpen(price)
                .setHigh(price)
                .setLow(price)
                .setClose(price)
                .setVolume(BigDecimal.ONE.setScale(18))
                .setVwap(null)
                .setTradeCount(null)
                .build();
    }

    static ConsumerRecord<String, Object> record(String topic, Object value) {
        return new ConsumerRecord<>(topic, 0, 0, "BTC/USD", value);
    }

    @Test
    void pushesTradesAsTickerWithTheReferencePrice() {
        hub.subscribe(session, "ticker:BTC/USD");
        given(references.open24h("BTC/USD")).willReturn(new BigDecimal("100"));

        consumer.onEvent(record("md.trades", PushFramesTest.trade("110")));

        assertThat(session.drain(1))
                .singleElement()
                .satisfies(frame -> assertThat(frame.json()).contains("\"p\":\"110\"", "\"chg24h\":\"10.0000\""));
    }

    @Test
    void pushesEveryTradeToTheTradesChannel() {
        hub.subscribe(session, "trades:BTC/USD");

        consumer.onEvent(record("md.trades", PushFramesTest.trade("110")));
        consumer.onEvent(record("md.trades", PushFramesTest.trade("111")));

        assertThat(session.drain(1))
                .singleElement()
                .satisfies(frame -> assertThat(frame.json())
                        .startsWith("{\"ch\":\"trades:BTC/USD\",\"data\":[{\"p\":\"110\"")
                        .contains("{\"p\":\"111\""));
    }

    @Test
    void doesNotReplaceANewerBarWithAnOlderOne() {
        hub.subscribe(session, "bars:BTC/USD:1m");

        consumer.onEvent(record("md.bars.1m", bar(MINUTE, "2")));
        consumer.onEvent(record("md.bars.1m", bar(MINUTE.minus(Duration.ofMinutes(3)), "1")));
        List<Frame> frames = session.drain(1);

        assertThat(frames)
                .singleElement()
                .satisfies(frame -> assertThat(frame.json()).contains("\"t\":" + MINUTE.toEpochMilli()));

        consumer.onEvent(record("md.bars.1m", bar(MINUTE, "3")));
        assertThat(session.drain(2))
                .as("the current bar is sent again when it changes")
                .singleElement()
                .satisfies(frame -> assertThat(frame.json()).contains("\"c\":\"3\""));
    }

    @Test
    void ignoresOtherRecords() {
        hub.subscribe(session, "ticker:BTC/USD");

        consumer.onEvent(record("md.trades", "not an event"));
        consumer.onEvent(record("md.trades", null));

        assertThat(session.drain(1)).isEmpty();
    }
}
