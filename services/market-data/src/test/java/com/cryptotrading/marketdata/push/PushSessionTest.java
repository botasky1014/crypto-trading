package com.cryptotrading.marketdata.push;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;
import org.springframework.web.reactive.socket.CloseStatus;

class PushSessionTest {

    static final PushSession.Settings SETTINGS =
            new PushSession.Settings(Duration.ofMillis(250), Duration.ofMillis(500), 3, 2);

    final List<CloseStatus> closed = new CopyOnWriteArrayList<>();
    final PushSession session = new PushSession("s1", "user-1", SETTINGS, closed::add);

    static Frame ticker(String symbol, String price) {
        return new Frame("ticker:" + symbol, "{\"p\":\"" + price + "\"}", Frame.Kind.TICKER, symbol, null);
    }

    static Frame book(String symbol, int version) {
        return new Frame("book:" + symbol, "{\"v\":" + version + "}", Frame.Kind.BOOK, symbol, null);
    }

    @Test
    void keepsOnlyTheLatestTickerPerChannelBetweenTwoTicks() {
        for (int i = 0; i < 100; i++) {
            session.offer(ticker("BTC/USD", "1" + i));
        }
        session.offer(ticker("ETH/USD", "2"));

        List<Frame> frames = session.drain(1);

        assertThat(frames).extracting(Frame::json).containsExactlyInAnyOrder("{\"p\":\"199\"}", "{\"p\":\"2\"}");
        assertThat(session.drain(2)).isEmpty();
    }

    static Frame trade(String symbol, int n) {
        return new Frame("trades:" + symbol, "{\"n\":" + n + "}", Frame.Kind.TRADES, symbol, null);
    }

    @Test
    void sendsEveryTradeOfATickAsOneListOldestFirst() {
        session.offer(trade("BTC/USD", 1));
        session.offer(trade("BTC/USD", 2));
        session.offer(trade("BTC/USD", 3));

        assertThat(session.drain(1))
                .extracting(Frame::json)
                .containsExactly("{\"ch\":\"trades:BTC/USD\",\"data\":[{\"n\":1},{\"n\":2},{\"n\":3}]}");
        assertThat(session.drain(2)).isEmpty();
    }

    @Test
    void keepsOnlyTheLastFiftyTradesForASlowClient() {
        for (int n = 1; n <= 120; n++) {
            session.offer(trade("BTC/USD", n));
        }

        String json = session.drain(1).getFirst().json();

        assertThat(json).startsWith("{\"ch\":\"trades:BTC/USD\",\"data\":[{\"n\":71},");
        assertThat(json).endsWith("{\"n\":120}]}");
        assertThat(json.split("\"n\"")).hasSize(PushSession.MAX_TRADES + 1);
    }

    @Test
    void sendsOrderBooksOnEverySecondTickOnly() {
        session.offer(book("BTC/USD", 1));
        assertThat(session.drain(1)).isEmpty();
        session.offer(book("BTC/USD", 2));
        assertThat(session.drain(2)).extracting(Frame::json).containsExactly("{\"v\":2}");
        session.offer(book("BTC/USD", 3));
        assertThat(session.drain(3)).isEmpty();
        assertThat(session.drain(4)).extracting(Frame::json).containsExactly("{\"v\":3}");
    }

    @Test
    void deliversRepliesAndUserMessagesInOrderBeforeMarketData() {
        session.offer(ticker("BTC/USD", "1"));
        session.offer(Frame.control("pong", "{\"op\":\"pong\"}"));
        session.offer(new Frame("user:orders", "{\"n\":1}", Frame.Kind.USER, null, null));

        assertThat(session.drain(1))
                .extracting(Frame::json)
                .containsExactly("{\"op\":\"pong\"}", "{\"n\":1}", "{\"p\":\"1\"}");
    }

    @Test
    void closesAConnectionWhoseQueueIsFull() {
        session.offer(Frame.control("pong", "1"));
        session.offer(Frame.control("pong", "2"));
        session.offer(Frame.control("pong", "3"));

        assertThat(closed)
                .singleElement()
                .satisfies(status -> assertThat(status.getCode()).isEqualTo(CloseStatus.SERVICE_OVERLOAD.getCode()));
        assertThat(session.drain(1)).extracting(Frame::json).containsExactly("1", "2");
    }

    @Test
    void limitsTheNumberOfChannels() {
        assertThat(session.addChannel("ticker:A/USD")).isTrue();
        assertThat(session.addChannel("ticker:B/USD")).isTrue();
        assertThat(session.addChannel("ticker:C/USD")).isTrue();
        assertThat(session.addChannel("ticker:A/USD")).as("already there").isTrue();
        assertThat(session.addChannel("ticker:D/USD")).isFalse();
    }

    @Test
    void forgetsPendingDataOfAChannelThatIsUnsubscribed() {
        session.addChannel("ticker:BTC/USD");
        session.offer(ticker("BTC/USD", "1"));
        session.removeChannel("ticker:BTC/USD");

        assertThat(session.drain(1)).isEmpty();
    }
}
