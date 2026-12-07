package com.cryptotrading.marketdata.push;

import static org.assertj.core.api.Assertions.assertThat;

import com.cryptotrading.events.marketdata.Bar;
import com.cryptotrading.events.marketdata.MarketTrade;
import com.cryptotrading.events.marketdata.OrderBookSnapshot;
import com.cryptotrading.events.marketdata.PriceLevel;
import com.cryptotrading.events.marketdata.Timeframe;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** The message formats of design.md 7.3. */
class PushFramesTest {

    static final Instant TIME = Instant.parse("2026-12-07T01:02:03.456789Z");

    final PushFrames frames = new PushFrames(JsonMapper.builder().build());

    static BigDecimal amount(String value) {
        return new BigDecimal(value).setScale(18);
    }

    static MarketTrade trade(String price) {
        return MarketTrade.newBuilder()
                .setEventId(UUID.randomUUID())
                .setOccurredAt(TIME)
                .setProducer("market-data")
                .setSymbol("BTC/USD")
                .setTime(TIME)
                .setPrice(amount(price))
                .setSize(amount("0.5"))
                .setTradeId(1L)
                .setTakerSide(null)
                .build();
    }

    @Test
    void tickerHasPriceChangeInPercentAndTime() {
        Frame frame = frames.ticker(trade("101.5"), new BigDecimal("100"));

        assertThat(frame.channel()).isEqualTo("ticker:BTC/USD");
        assertThat(frame.kind()).isEqualTo(Frame.Kind.TICKER);
        assertThat(frame.sourceTime()).isEqualTo(TIME);
        assertThat(frame.json())
                .isEqualTo("{\"ch\":\"ticker:BTC/USD\",\"data\":{\"p\":\"101.5\",\"chg24h\":\"1.5000\",\"ts\":"
                        + TIME.toEpochMilli() + "}}");
    }

    @Test
    void tradeHasPriceSizeSideAndTime() {
        Frame frame = frames.trade(trade("101.5"));

        assertThat(frame.channel()).isEqualTo("trades:BTC/USD");
        assertThat(frame.kind()).isEqualTo(Frame.Kind.TRADES);
        assertThat(frame.json())
                .isEqualTo("{\"p\":\"101.5\",\"s\":\"0.5\",\"side\":null,\"ts\":" + TIME.toEpochMilli() + "}");
        MarketTrade sell = MarketTrade.newBuilder(trade("99"))
                .setTakerSide(com.cryptotrading.events.marketdata.TakerSide.SELL)
                .build();
        assertThat(frames.trade(sell).json()).contains("\"side\":\"SELL\"");
    }

    @Test
    void tickerChangeIsNullWithoutReference() {
        assertThat(frames.ticker(trade("101.5"), null).json()).contains("\"chg24h\":null");
    }

    @Test
    void bookHasLevelsAsPairsOfStrings() {
        OrderBookSnapshot snapshot = OrderBookSnapshot.newBuilder()
                .setEventId(UUID.randomUUID())
                .setOccurredAt(TIME)
                .setProducer("market-data")
                .setSymbol("ETH/USD")
                .setTime(TIME)
                .setBids(List.of(
                        new PriceLevel(amount("3000.1"), amount("2")), new PriceLevel(amount("3000"), amount("0.25"))))
                .setAsks(List.of(new PriceLevel(amount("3000.5"), amount("1"))))
                .build();

        Frame frame = frames.book(snapshot);

        assertThat(frame.kind()).isEqualTo(Frame.Kind.BOOK);
        assertThat(frame.json())
                .isEqualTo("{\"ch\":\"book:ETH/USD\",\"data\":{\"bids\":[[\"3000.1\",\"2\"],[\"3000\",\"0.25\"]],"
                        + "\"asks\":[[\"3000.5\",\"1\"]],\"ts\":" + TIME.toEpochMilli() + "}}");
    }

    @Test
    void barHasStartAndPrices() {
        Instant start = Instant.parse("2026-12-07T01:00:00Z");
        Bar bar = Bar.newBuilder()
                .setEventId(UUID.randomUUID())
                .setOccurredAt(TIME)
                .setProducer("market-data")
                .setSymbol("BTC/USD")
                .setTimeframe(Timeframe.M5)
                .setStartTime(start)
                .setOpen(amount("1"))
                .setHigh(amount("3"))
                .setLow(amount("0.5"))
                .setClose(amount("2"))
                .setVolume(amount("10.25"))
                .setVwap(null)
                .setTradeCount(null)
                .build();

        Frame frame = frames.bar(bar);

        assertThat(frame.kind()).isEqualTo(Frame.Kind.BARS);
        assertThat(frame.json())
                .isEqualTo("{\"ch\":\"bars:BTC/USD:5m\",\"data\":{\"t\":" + start.toEpochMilli()
                        + ",\"o\":\"1\",\"h\":\"3\",\"l\":\"0.5\",\"c\":\"2\",\"v\":\"10.25\"}}");
    }

    @Test
    void repliesAreControlMessages() {
        assertThat(frames.pong().json()).isEqualTo("{\"op\":\"pong\"}");
        assertThat(frames.error("INVALID_CHANNEL", List.of("x")).json())
                .isEqualTo("{\"op\":\"error\",\"code\":\"INVALID_CHANNEL\",\"channels\":[\"x\"]}");
        assertThat(frames.error("INVALID_MESSAGE", List.of()).json())
                .isEqualTo("{\"op\":\"error\",\"code\":\"INVALID_MESSAGE\"}");
    }
}
