package com.cryptotrading.marketdata.stream;

import static org.assertj.core.api.Assertions.assertThat;

import com.cryptotrading.alpaca.model.stream.MinuteBar;
import com.cryptotrading.alpaca.model.stream.QuoteTick;
import com.cryptotrading.alpaca.model.stream.TradeTick;
import com.cryptotrading.events.marketdata.Bar;
import com.cryptotrading.events.marketdata.MarketQuote;
import com.cryptotrading.events.marketdata.MarketTrade;
import com.cryptotrading.events.marketdata.TakerSide;
import com.cryptotrading.events.marketdata.Timeframe;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

class MarketEventMapperTest {

    static final Instant NOW = Instant.parse("2026-12-06T12:00:00.123456789Z");
    final MarketEventMapper mapper = new MarketEventMapper(Clock.fixed(NOW, ZoneOffset.UTC));

    @Test
    void tradeKeepsThePricesAndMapsTheTakerSide() {
        TradeTick tick = new TradeTick(
                "BTC/USD",
                Instant.parse("2026-12-06T11:59:59.987654321Z"),
                new BigDecimal("45092.138"),
                new BigDecimal("0.000434954"),
                42L,
                "S");

        MarketTrade trade = mapper.trade(tick);

        assertThat(trade.getEventType()).isEqualTo("MarketTrade");
        assertThat(trade.getProducer()).isEqualTo("market-data");
        assertThat(trade.getEventId()).isNotNull();
        assertThat(trade.getOccurredAt()).isEqualTo(Instant.parse("2026-12-06T12:00:00.123456Z"));
        assertThat(trade.getTime()).isEqualTo(Instant.parse("2026-12-06T11:59:59.987654Z"));
        assertThat(trade.getSymbol()).isEqualTo("BTC/USD");
        assertThat(trade.getPrice()).isEqualByComparingTo("45092.138");
        assertThat(trade.getSize()).isEqualByComparingTo("0.000434954");
        assertThat(trade.getTradeId()).isEqualTo(42L);
        assertThat(trade.getTakerSide()).isEqualTo(TakerSide.SELL);
        assertThat(mapper.trade(withSide(tick, "B")).getTakerSide()).isEqualTo(TakerSide.BUY);
        assertThat(mapper.trade(withSide(tick, null)).getTakerSide()).isNull();
        assertThat(mapper.trade(tick).getEventId()).isNotEqualTo(trade.getEventId());
    }

    static TradeTick withSide(TradeTick tick, String side) {
        return new TradeTick(tick.symbol(), tick.time(), tick.price(), tick.size(), tick.id(), side);
    }

    @Test
    void moreThan18DecimalsAreTruncatedForTheAvroDecimal() {
        TradeTick tick =
                new TradeTick("BTC/USD", NOW, new BigDecimal("1.12345678901234567899"), new BigDecimal("1"), 1L, null);

        assertThat(mapper.trade(tick).getPrice().toPlainString()).isEqualTo("1.123456789012345678");
    }

    @Test
    void quote() {
        MarketQuote quote = mapper.quote(new QuoteTick(
                "ETH/USD",
                NOW,
                new BigDecimal("3000.1"),
                new BigDecimal("2"),
                new BigDecimal("3000.2"),
                new BigDecimal("1.5")));

        assertThat(quote.getEventType()).isEqualTo("MarketQuote");
        assertThat(quote.getBidPrice()).isEqualByComparingTo("3000.1");
        assertThat(quote.getBidSize()).isEqualByComparingTo("2");
        assertThat(quote.getAskPrice()).isEqualByComparingTo("3000.2");
        assertThat(quote.getAskSize()).isEqualByComparingTo("1.5");
    }

    @Test
    void minuteBarWithAndWithoutOptionalFields() {
        Instant start = Instant.parse("2026-12-06T11:59:00Z");
        MinuteBar full = new MinuteBar(
                "SOL/USD",
                start,
                new BigDecimal("100"),
                new BigDecimal("101"),
                new BigDecimal("99"),
                new BigDecimal("100.5"),
                new BigDecimal("12.5"),
                17L,
                new BigDecimal("100.2"));

        Bar bar = mapper.minuteBar(full);
        Bar bare = mapper.minuteBar(new MinuteBar(
                "SOL/USD",
                start,
                BigDecimal.ONE,
                BigDecimal.ONE,
                BigDecimal.ONE,
                BigDecimal.ONE,
                BigDecimal.ZERO,
                null,
                null));

        assertThat(bar.getTimeframe()).isEqualTo(Timeframe.M1);
        assertThat(bar.getStartTime()).isEqualTo(start);
        assertThat(bar.getHigh()).isEqualByComparingTo("101");
        assertThat(bar.getVwap()).isEqualByComparingTo("100.2");
        assertThat(bar.getTradeCount()).isEqualTo(17L);
        assertThat(bare.getVwap()).isNull();
        assertThat(bare.getTradeCount()).isNull();
    }
}
