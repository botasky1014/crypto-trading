package com.cryptotrading.order.listener;

import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;

import com.cryptotrading.alpaca.model.stream.TradeUpdate;
import com.cryptotrading.alpaca.model.stream.TradeUpdateEvent;
import com.cryptotrading.alpaca.stream.TradeUpdatesStream;
import com.cryptotrading.common.leader.LeaderGrantedEvent;
import com.cryptotrading.common.leader.LeaderRevokedEvent;
import com.cryptotrading.order.service.TradeUpdateService;
import org.junit.jupiter.api.Test;

class TradeUpdatesListenerTest {

    final TradeUpdatesStream stream = mock(TradeUpdatesStream.class);
    final TradeUpdateService service = mock(TradeUpdateService.class);
    final TradeUpdatesListener listener = new TradeUpdatesListener(stream, service);

    @Test
    void onlyTheLeaderHoldsTheConnection() {
        then(stream).should(never()).start();

        listener.onLeaderGranted(new LeaderGrantedEvent("order-trade-updates", 3));
        then(stream).should().start();

        listener.onLeaderRevoked(new LeaderRevokedEvent("order-trade-updates", 3));
        then(stream).should().stop();
    }

    @Test
    void updatesAreAppliedOffTheStreamThreadInArrivalOrder() throws InterruptedException {
        TradeUpdate first = update("fill");
        TradeUpdate second = update("partial_fill");

        listener.onTradeUpdate(first);
        listener.onTradeUpdate(second);

        var order = org.mockito.Mockito.inOrder(service);
        order.verify(service, timeout(2000)).handle(first);
        order.verify(service, timeout(2000)).handle(second);
        listener.shutdown();
    }

    private static TradeUpdate update(String name) {
        return new TradeUpdate(TradeUpdateEvent.of(name), name, null, null, null, null, null, null, "{}");
    }
}
