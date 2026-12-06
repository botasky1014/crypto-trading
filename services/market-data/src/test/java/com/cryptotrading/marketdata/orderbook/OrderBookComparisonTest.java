package com.cryptotrading.marketdata.orderbook;

import static org.assertj.core.api.Assertions.assertThat;

import com.cryptotrading.alpaca.model.marketdata.PriceLevel;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class OrderBookComparisonTest {

    static PriceLevel level(int price) {
        return new PriceLevel(BigDecimal.valueOf(price), BigDecimal.ONE);
    }

    static List<PriceLevel> bids(int from) {
        return IntStream.range(0, 10).mapToObj(i -> level(from - i)).toList();
    }

    static List<PriceLevel> asks(int from) {
        return IntStream.range(0, 10).mapToObj(i -> level(from + i)).toList();
    }

    static LocalOrderBook.Snapshot local(List<PriceLevel> bids, List<PriceLevel> asks) {
        return new LocalOrderBook.Snapshot("BTC/USD", Instant.EPOCH, bids, asks);
    }

    @Test
    void sameLevelsMatchEvenWithOtherSizesAndScales() {
        List<PriceLevel> remoteBids = bids(100).stream()
                .map(l -> new PriceLevel(l.price().setScale(3), new BigDecimal("7")))
                .toList();

        OrderBookComparison result = OrderBookComparison.of(local(bids(100), asks(101)), remoteBids, asks(101), 10);

        assertThat(result.bidMismatch()).isZero();
        assertThat(result.askMismatch()).isZero();
        assertThat(result.exceeds(0.5)).isFalse();
    }

    @Test
    void shiftedBookExceedsTheThreshold() {
        // Local bids are 6 levels off: 6 of the 10 REST prices are missing.
        OrderBookComparison result = OrderBookComparison.of(local(bids(94), asks(101)), bids(100), asks(101), 10);

        assertThat(result.bidMismatch()).isEqualTo(0.6);
        assertThat(result.exceeds(0.5)).isTrue();
    }

    @Test
    void smallDifferenceIsTolerated() {
        // Two levels moved between the two snapshots.
        OrderBookComparison result = OrderBookComparison.of(local(bids(98), asks(101)), bids(100), asks(101), 10);

        assertThat(result.bidMismatch()).isEqualTo(0.2);
        assertThat(result.exceeds(0.5)).isFalse();
    }

    @Test
    void crossedLocalBookAlwaysFails() {
        OrderBookComparison result = OrderBookComparison.of(local(bids(105), asks(101)), bids(105), asks(101), 10);

        assertThat(result.crossed()).isTrue();
        assertThat(result.exceeds(1.0)).isTrue();
    }

    @Test
    void emptyRemoteSideIsNoMismatch() {
        assertThat(OrderBookComparison.of(local(List.of(), List.of()), List.of(), List.of(), 10)
                        .exceeds(0))
                .isFalse();
    }
}
