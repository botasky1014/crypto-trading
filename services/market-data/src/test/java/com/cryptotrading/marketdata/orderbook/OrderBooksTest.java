package com.cryptotrading.marketdata.orderbook;

import static org.assertj.core.api.Assertions.assertThat;

import com.cryptotrading.alpaca.model.marketdata.PriceLevel;
import com.cryptotrading.alpaca.model.stream.OrderbookUpdate;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class OrderBooksTest {

    static final Instant T = Instant.parse("2026-12-06T12:00:00Z");

    final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    final OrderBooks books = new OrderBooks(meters);

    static OrderbookUpdate message(String symbol, boolean reset, String bid) {
        return new OrderbookUpdate(
                symbol, T, List.of(new PriceLevel(new BigDecimal(bid), BigDecimal.ONE)), List.of(), reset);
    }

    @Test
    void resetMessageBuildsTheBookUpdatesFollow() {
        books.onOrderbook(message("BTC/USD", false, "99"));
        books.onOrderbook(message("BTC/USD", true, "100"));
        books.onOrderbook(message("BTC/USD", false, "101"));

        assertThat(books.get("BTC/USD").orElseThrow().top(20).bids())
                .extracting(PriceLevel::price)
                .map(BigDecimal::toPlainString)
                .containsExactly("101", "100");
        assertThat(meters.get("md.orderbook.updates.ignored")
                        .tag("symbol", "BTC/USD")
                        .counter()
                        .count())
                .isEqualTo(1);
        assertThat(meters.get("md.orderbook.rebuild")
                        .tags("symbol", "BTC/USD", "reason", "snapshot")
                        .counter()
                        .count())
                .isEqualTo(1);
        assertThat(books.readySymbols()).containsExactly("BTC/USD");
    }

    @Test
    void reconnectMakesEveryBookWaitForANewSnapshot() {
        books.onOrderbook(message("BTC/USD", true, "100"));
        books.onOrderbook(message("ETH/USD", true, "3000"));

        books.onConnected();
        books.onOrderbook(message("BTC/USD", false, "101"));

        assertThat(books.readySymbols()).isEmpty();
        assertThat(books.get("BTC/USD").orElseThrow().top(20).bids()).isEmpty();

        books.onOrderbook(message("BTC/USD", true, "102"));
        assertThat(books.readySymbols()).containsExactly("BTC/USD");
    }

    @Test
    void rebuildFromRestAndRetain() {
        books.onOrderbook(message("BTC/USD", true, "100"));
        books.onOrderbook(message("DOGE/USD", true, "0.1"));

        books.rebuildFrom("BTC/USD", List.of(new PriceLevel(new BigDecimal("200"), BigDecimal.ONE)), List.of(), T);
        books.retain(Set.of("BTC/USD"));

        assertThat(books.readySymbols()).containsExactly("BTC/USD");
        assertThat(books.get("BTC/USD").orElseThrow().top(1).bids().getFirst().price())
                .isEqualByComparingTo("200");
        assertThat(meters.get("md.orderbook.rebuild")
                        .tags("reason", "check")
                        .counter()
                        .count())
                .isEqualTo(1);

        books.clear();
        assertThat(books.all()).isEmpty();
    }
}
