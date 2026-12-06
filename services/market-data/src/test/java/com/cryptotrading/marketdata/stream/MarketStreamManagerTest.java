package com.cryptotrading.marketdata.stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.cryptotrading.alpaca.model.Symbol;
import com.cryptotrading.alpaca.stream.MarketDataStream;
import com.cryptotrading.common.leader.LeaderGrantedEvent;
import com.cryptotrading.common.leader.LeaderRevokedEvent;
import com.cryptotrading.marketdata.orderbook.OrderBooks;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.cloud.context.environment.EnvironmentChangeEvent;
import org.springframework.mock.env.MockEnvironment;

class MarketStreamManagerTest {

    final MarketDataStream stream = mock(MarketDataStream.class);
    final MarketDataPublisher publisher = mock(MarketDataPublisher.class);
    final LastPriceWriter lastPrices = mock(LastPriceWriter.class);
    final MockEnvironment environment = new MockEnvironment()
            .withProperty("market-data.subscriptions[0]", "BTC/USD")
            .withProperty("market-data.subscriptions[1]", "ETH/USD")
            .withProperty("market-data.subscriptions[2]", "not a pair");
    final OrderBooks orderBooks = mock(OrderBooks.class);
    final BarBackfill backfill = mock(BarBackfill.class);
    final MarketStreamManager manager =
            new MarketStreamManager(stream, publisher, orderBooks, lastPrices, backfill, environment);

    static Symbol symbol(String value) {
        return Symbol.parse(value);
    }

    @Test
    void publisherAndOrderBooksListenToTheStream() {
        verify(stream).addListener(publisher);
        verify(stream).addListener(orderBooks);
    }

    @Test
    void streamOpensWithTheSubscriptionsWhenElectedAndClosesWhenRevoked() {
        Map<String, Instant> lastBars = Map.of("BTC/USD", Instant.parse("2026-12-07T10:00:00Z"));
        given(backfill.lastBarTimes(Set.of(symbol("BTC/USD"), symbol("ETH/USD"))))
                .willReturn(lastBars);

        manager.onLeaderGranted(new LeaderGrantedEvent("market-data", 4));
        manager.onLeaderRevoked(new LeaderRevokedEvent("market-data", 4));

        InOrder order = inOrder(stream, lastPrices, orderBooks, backfill);
        // The last bar times are read before the stream can move them.
        order.verify(backfill).lastBarTimes(Set.of(symbol("BTC/USD"), symbol("ETH/USD")));
        order.verify(stream).setSymbols(Set.of(symbol("BTC/USD"), symbol("ETH/USD")));
        order.verify(stream).start();
        order.verify(backfill).startAsync(lastBars, 4);
        order.verify(stream).stop();
        order.verify(lastPrices).clear();
        order.verify(orderBooks).clear();
    }

    @Test
    void subscriptionChangeInNacosIsApplied() {
        environment.setProperty("market-data.subscriptions[1]", "SOL/USD");

        manager.onEnvironmentChange(new EnvironmentChangeEvent(Set.of("market-data.subscriptions[1]")));

        verify(stream).setSymbols(Set.of(symbol("BTC/USD"), symbol("SOL/USD")));
        verify(orderBooks).retain(Set.of("BTC/USD", "SOL/USD"));
    }

    @Test
    void otherChangesAreIgnored() {
        manager.onEnvironmentChange(new EnvironmentChangeEvent(Set.of("market-data.assets.min-order-notional")));

        verify(stream, never()).setSymbols(any());
    }

    @Test
    void invalidEntriesAreLeftOutInOrder() {
        assertThat(manager.subscriptions()).containsExactly(symbol("BTC/USD"), symbol("ETH/USD"));
    }
}
