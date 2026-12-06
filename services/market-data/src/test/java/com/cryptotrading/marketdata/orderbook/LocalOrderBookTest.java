package com.cryptotrading.marketdata.orderbook;

import static org.assertj.core.api.Assertions.assertThat;

import com.cryptotrading.alpaca.model.marketdata.PriceLevel;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

class LocalOrderBookTest {

    static final Instant T1 = Instant.parse("2026-12-06T12:00:00Z");
    static final Instant T2 = Instant.parse("2026-12-06T12:00:01Z");

    final LocalOrderBook book = new LocalOrderBook("BTC/USD");

    static PriceLevel level(String price, String size) {
        return new PriceLevel(new BigDecimal(price), new BigDecimal(size));
    }

    static List<String> prices(List<PriceLevel> levels) {
        return levels.stream()
                .map(l -> l.price().toPlainString() + "x" + l.size().toPlainString())
                .toList();
    }

    @Test
    void snapshotIsSortedBestFirst() {
        book.replace(
                List.of(level("99", "1"), level("100", "2"), level("98", "3")),
                List.of(level("102", "1"), level("101", "2"), level("103", "3")),
                T1);

        LocalOrderBook.Snapshot top = book.top(20);

        assertThat(prices(top.bids())).containsExactly("100x2", "99x1", "98x3");
        assertThat(prices(top.asks())).containsExactly("101x2", "102x1", "103x3");
        assertThat(top.time()).isEqualTo(T1);
        assertThat(top.isCrossed()).isFalse();
    }

    @Test
    void updatesSetAddAndRemoveLevels() {
        book.replace(List.of(level("100", "2"), level("99", "1")), List.of(level("101", "2"), level("102", "1")), T1);

        boolean applied = book.update(
                // 100 changes, 99.5 is new, 99 is removed.
                List.of(level("100", "5"), level("99.5", "1"), level("99", "0")),
                // 101 removed (written as 0.000), 103 new.
                List.of(level("101", "0.000"), level("103", "4")),
                T2);

        assertThat(applied).isTrue();
        LocalOrderBook.Snapshot top = book.top(20);
        assertThat(prices(top.bids())).containsExactly("100x5", "99.5x1");
        assertThat(prices(top.asks())).containsExactly("102x1", "103x4");
        assertThat(top.time()).isEqualTo(T2);
    }

    @Test
    void sameValueWithAnotherScaleIsOneLevel() {
        book.replace(List.of(level("100.0", "1")), List.of(), T1);

        book.update(List.of(level("100.00", "0")), List.of(), T2);

        assertThat(book.top(20).bids()).isEmpty();
    }

    @Test
    void snapshotReplacesEverything() {
        book.replace(List.of(level("100", "1")), List.of(level("101", "1")), T1);

        book.replace(List.of(level("90", "1")), List.of(level("91", "1")), T2);

        assertThat(prices(book.top(20).bids())).containsExactly("90x1");
        assertThat(prices(book.top(20).asks())).containsExactly("91x1");
    }

    @Test
    void updatesBeforeTheFirstSnapshotOrAfterInvalidateAreIgnored() {
        assertThat(book.update(List.of(level("100", "1")), List.of(), T1)).isFalse();
        assertThat(book.isReady()).isFalse();

        book.replace(List.of(level("100", "1")), List.of(), T1);
        book.invalidate();

        assertThat(book.update(List.of(level("99", "1")), List.of(), T2)).isFalse();
        assertThat(book.top(20).bids()).isEmpty();
        assertThat(book.takeChanged(20)).isNull();
    }

    @Test
    void topIsLimitedToTheDepth() {
        List<PriceLevel> bids = new java.util.ArrayList<>();
        for (int i = 1; i <= 30; i++) {
            bids.add(level(String.valueOf(1000 - i), "1"));
        }
        book.replace(bids, List.of(), T1);

        assertThat(book.top(20).bids())
                .hasSize(20)
                .first()
                .extracting(PriceLevel::price)
                .isEqualTo(new BigDecimal("999"));
        assertThat(book.top(20).bids().getLast().price()).isEqualByComparingTo("980");
    }

    @Test
    void takeChangedReturnsEachChangeOnce() {
        book.replace(List.of(level("100", "1")), List.of(level("101", "1")), T1);

        assertThat(book.takeChanged(20)).isNotNull();
        assertThat(book.takeChanged(20)).isNull();

        book.update(List.of(level("100", "2")), List.of(), T2);
        book.update(List.of(level("100", "3")), List.of(), T2);
        LocalOrderBook.Snapshot changed = book.takeChanged(20);

        assertThat(changed).isNotNull();
        assertThat(prices(changed.bids())).containsExactly("100x3");
        assertThat(book.takeChanged(20)).isNull();
    }

    @Test
    void crossedBookIsDetected() {
        book.replace(List.of(level("101", "1")), List.of(level("101", "1")), T1);

        assertThat(book.top(20).isCrossed()).isTrue();
    }
}
