package com.cryptotrading.marketdata.stream;

import com.cryptotrading.alpaca.model.stream.MinuteBar;
import com.cryptotrading.alpaca.model.stream.QuoteTick;
import com.cryptotrading.alpaca.model.stream.TradeTick;
import com.cryptotrading.common.core.money.Decimals;
import com.cryptotrading.events.marketdata.Bar;
import com.cryptotrading.events.marketdata.MarketQuote;
import com.cryptotrading.events.marketdata.MarketTrade;
import com.cryptotrading.events.marketdata.TakerSide;
import com.cryptotrading.events.marketdata.Timeframe;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** Alpaca stream messages → market data events (design.md 6.2). */
final class MarketEventMapper {

    static final String PRODUCER = "market-data";

    private final Clock clock;

    MarketEventMapper(Clock clock) {
        this.clock = clock;
    }

    MarketTrade trade(TradeTick trade) {
        return MarketTrade.newBuilder()
                .setEventId(UUID.randomUUID())
                .setOccurredAt(now())
                .setProducer(PRODUCER)
                .setSymbol(trade.symbol())
                .setTime(micros(trade.time()))
                .setPrice(amount(trade.price()))
                .setSize(amount(trade.size()))
                .setTradeId(trade.id())
                .setTakerSide(takerSide(trade.takerSide()))
                .build();
    }

    MarketQuote quote(QuoteTick quote) {
        return MarketQuote.newBuilder()
                .setEventId(UUID.randomUUID())
                .setOccurredAt(now())
                .setProducer(PRODUCER)
                .setSymbol(quote.symbol())
                .setTime(micros(quote.time()))
                .setBidPrice(amount(quote.bidPrice()))
                .setBidSize(amount(quote.bidSize()))
                .setAskPrice(amount(quote.askPrice()))
                .setAskSize(amount(quote.askSize()))
                .build();
    }

    Bar minuteBar(MinuteBar bar) {
        BigDecimal vwap = bar.vwap();
        return Bar.newBuilder()
                .setEventId(UUID.randomUUID())
                .setOccurredAt(now())
                .setProducer(PRODUCER)
                .setSymbol(bar.symbol())
                .setTimeframe(Timeframe.M1)
                .setStartTime(micros(bar.time()))
                .setOpen(amount(bar.open()))
                .setHigh(amount(bar.high()))
                .setLow(amount(bar.low()))
                .setClose(amount(bar.close()))
                .setVolume(amount(bar.volume()))
                .setVwap(vwap == null ? null : amount(vwap))
                .setTradeCount(bar.tradeCount())
                .build();
    }

    private Instant now() {
        return micros(clock.instant());
    }

    /** Events carry microseconds (Avro timestamp-micros). */
    private static Instant micros(Instant time) {
        return time.truncatedTo(ChronoUnit.MICROS);
    }

    /** Avro decimal(38, 18) rejects more decimals; Alpaca sends at most 9, this only guards the contract. */
    private static BigDecimal amount(BigDecimal value) {
        return value.scale() > Decimals.STORAGE_SCALE ? Decimals.roundDown(value, Decimals.STORAGE_SCALE) : value;
    }

    private static @Nullable TakerSide takerSide(@Nullable String side) {
        if ("B".equals(side)) {
            return TakerSide.BUY;
        }
        if ("S".equals(side)) {
            return TakerSide.SELL;
        }
        return null;
    }
}
