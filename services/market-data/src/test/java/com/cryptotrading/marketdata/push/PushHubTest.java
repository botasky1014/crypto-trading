package com.cryptotrading.marketdata.push;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;
import org.reactivestreams.Subscription;
import reactor.core.publisher.BaseSubscriber;
import reactor.test.scheduler.VirtualTimeScheduler;

/** Coalescing per connection and a slow client next to a fast one (design.md 5.2.5), on virtual time. */
class PushHubTest {

    static final Duration TICK = Duration.ofMillis(250);

    final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    final PushHub hub = new PushHub(mock(UserChannelRelay.class), meters);
    final VirtualTimeScheduler time = VirtualTimeScheduler.create();

    /** Takes what it is given; requests {@code initial} messages at first and more only when told to. */
    static class Client extends BaseSubscriber<Frame> {

        final List<Frame> received = new CopyOnWriteArrayList<>();
        final long initial;

        Client(long initial) {
            this.initial = initial;
        }

        @Override
        protected void hookOnSubscribe(Subscription subscription) {
            if (initial > 0) {
                request(initial);
            }
        }

        @Override
        protected void hookOnNext(Frame frame) {
            received.add(frame);
        }
    }

    PushSession connect(String id, Client client) {
        PushSession session = new PushSession(id, "user-" + id, PushSessionTest.SETTINGS, status -> {});
        hub.register(session);
        hub.subscribe(session, "ticker:BTC/USD");
        hub.subscribe(session, "book:BTC/USD");
        session.output(time).subscribe(client);
        return session;
    }

    /** 20 trades and 5 order books per second for {@code seconds}. */
    void publishFor(int seconds) {
        for (int step = 0; step < seconds * 20; step++) {
            hub.publish(PushSessionTest.ticker("BTC/USD", Integer.toString(step)));
            if (step % 4 == 0) {
                hub.publish(PushSessionTest.book("BTC/USD", step));
            }
            time.advanceTimeBy(Duration.ofMillis(50));
        }
    }

    @Test
    void sendsAtMostFourTickersAndTwoBooksPerSecond() {
        Client client = new Client(Long.MAX_VALUE);
        connect("fast", client);

        publishFor(10);

        long tickers = client.received.stream()
                .filter(f -> f.kind() == Frame.Kind.TICKER)
                .count();
        long books = client.received.stream()
                .filter(f -> f.kind() == Frame.Kind.BOOK)
                .count();
        // 200 trades and 50 books in 10 seconds become one ticker per 250 ms and one book per 500 ms.
        assertThat(tickers).isBetween(39L, 40L);
        assertThat(books).isBetween(19L, 20L);
    }

    @Test
    void aSlowClientDoesNotHoldUpOthersAndGetsOnlyTheLatestValues() {
        Client fast = new Client(Long.MAX_VALUE);
        Client slow = new Client(0);
        connect("fast", fast);
        connect("slow", slow);

        publishFor(10);

        // The fast client got everything in time although the slow one has not taken a single message.
        assertThat(fast.received.stream().filter(f -> f.kind() == Frame.Kind.TICKER))
                .hasSizeBetween(39, 40);
        assertThat(slow.received).isEmpty();

        // When the slow client can take messages again, it gets the latest values only, not the backlog.
        slow.request(Long.MAX_VALUE);
        time.advanceTimeBy(TICK.multipliedBy(2));
        assertThat(slow.received).extracting(Frame::json).containsExactlyInAnyOrder("{\"p\":\"199\"}", "{\"v\":196}");
    }

    @Test
    void aNewSubscriberGetsTheLatestValueRightAway() {
        hub.publish(
                new Frame("ticker:BTC/USD", "{\"p\":\"42\"}", Frame.Kind.TICKER, "BTC/USD", java.time.Instant.EPOCH));
        Client client = new Client(Long.MAX_VALUE);
        connect("late", client);

        time.advanceTimeBy(TICK);

        assertThat(client.received).extracting(Frame::json).contains("{\"p\":\"42\"}");
        assertThat(client.received)
                .allSatisfy(frame -> assertThat(frame.sourceTime())
                        .as("a cached value is not counted as latency")
                        .isNull());
    }

    @Test
    void aNewTradesSubscriberGetsTheRecentTrades() {
        for (int n = 1; n <= 60; n++) {
            hub.publish(PushSessionTest.trade("BTC/USD", n));
        }
        PushSession session = new PushSession("t", "u", PushSessionTest.SETTINGS, status -> {});
        hub.register(session);
        hub.subscribe(session, "trades:BTC/USD");

        String json = session.drain(1).getFirst().json();

        assertThat(json).startsWith("{\"ch\":\"trades:BTC/USD\",\"data\":[{\"n\":11},");
        assertThat(json).endsWith("{\"n\":60}]}");
    }

    @Test
    void countsConnections() {
        PushSession first = connect("a", new Client(1));
        connect("b", new Client(1));
        assertThat(meters.get("push.ws.connections.current").gauge().value()).isEqualTo(2);

        hub.unregister(first);

        assertThat(meters.get("push.ws.connections.current").gauge().value()).isEqualTo(1);
        assertThat(hub.connections()).isEqualTo(1);
    }
}
