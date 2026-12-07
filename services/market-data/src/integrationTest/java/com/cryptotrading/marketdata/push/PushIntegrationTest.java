package com.cryptotrading.marketdata.push;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import com.cryptotrading.marketdata.service.WsTicketService;
import com.redis.testcontainers.RedisContainer;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.net.http.WebSocketHandshakeException;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * Browser push end to end over a real WebSocket on the service's Tomcat port (design.md 5.2.5, 7.3): tickets, the
 * protocol, coalescing and user notifications. Market messages are fed to the hub like the Kafka consumer would.
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "alpaca.key-id=test-key",
            "alpaca.secret-key=test-secret",
            "alpaca.trading-url=http://localhost:1",
            "alpaca.data-url=http://localhost:1",
            "market-data.assets.sync-at-startup=false",
            "market-data.subscriptions=BTC/USD,ETH/USD",
            "market-data.push.ticket-ttl=2s",
            "crypto-trading.leader.enabled=false",
            "apicurio.registry.url=http://localhost:1/apis/registry/v3",
            "spring.kafka.listener.auto-startup=false",
            "spring.kafka.streams.auto-startup=false",
            "spring.flyway.create-schemas=true"
        })
@TestPropertySource(locations = "classpath:no-nacos.properties")
@Testcontainers
class PushIntegrationTest {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(
            DockerImageName.parse("timescale/timescaledb:2.32.1-pg18").asCompatibleSubstituteFor("postgres"));

    @Container
    @ServiceConnection
    static final RedisContainer REDIS = new RedisContainer(DockerImageName.parse("redis:8.8.4-alpine"));

    @LocalServerPort
    int port;

    @Autowired
    WsTicketService tickets;

    @Autowired
    PushHub hub;

    @Autowired
    StringRedisTemplate redis;

    final HttpClient http = HttpClient.newHttpClient();
    final List<WebSocket> open = new CopyOnWriteArrayList<>();

    /** Collects text messages. */
    static class Received implements WebSocket.Listener {

        final List<String> messages = new CopyOnWriteArrayList<>();
        final CompletableFuture<Integer> closed = new CompletableFuture<>();
        private final StringBuilder partial = new StringBuilder();

        @Override
        public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
            partial.append(data);
            if (last) {
                messages.add(partial.toString());
                partial.setLength(0);
            }
            webSocket.request(1);
            return null;
        }

        @Override
        public CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
            closed.complete(statusCode);
            return null;
        }

        List<String> on(String channel) {
            return messages.stream()
                    .filter(m -> m.startsWith("{\"ch\":\"" + channel + "\""))
                    .toList();
        }
    }

    @AfterEach
    void closeAll() {
        open.forEach(WebSocket::abort);
    }

    WebSocket connect(String ticket, Received listener) throws Exception {
        WebSocket webSocket = http.newWebSocketBuilder()
                .buildAsync(URI.create("ws://localhost:" + port + "/ws?ticket=" + ticket), listener)
                .get(5, TimeUnit.SECONDS);
        open.add(webSocket);
        return webSocket;
    }

    static void assertRejected(ThrowingRunnable connect) {
        assertThatThrownBy(connect::run)
                .isInstanceOf(ExecutionException.class)
                .cause()
                .isInstanceOfSatisfying(
                        WebSocketHandshakeException.class,
                        e -> assertThat(e.getResponse().statusCode()).isEqualTo(401));
    }

    interface ThrowingRunnable {
        void run() throws Exception;
    }

    static Frame frame(String channel, Frame.Kind kind, int value) {
        return new Frame(channel, "{\"ch\":\"" + channel + "\",\"data\":" + value + "}", kind, null, null);
    }

    void send(WebSocket webSocket, String text) {
        webSocket.sendText(text, true).join();
    }

    @Test
    void aTicketOpensOneConnectionOnly() throws Exception {
        String ticket = tickets.issue("user-1").ticket();

        connect(ticket, new Received());

        assertRejected(() -> connect(ticket, new Received()));
        assertRejected(() -> connect("unknown-" + ticket.substring(8), new Received()));
    }

    @Test
    void aTicketExpires() throws Exception {
        String ticket = tickets.issue("user-1").ticket();
        assertThat(redis.getExpire("push:ticket:" + ticket)).isBetween(1L, 2L);

        Thread.sleep(2_500);

        assertRejected(() -> connect(ticket, new Received()));
    }

    @Test
    void pushesCoalescedTickersOfSubscribedChannels() throws Exception {
        Received received = new Received();
        WebSocket webSocket = connect(tickets.issue("user-1").ticket(), received);
        send(webSocket, "{\"op\":\"subscribe\",\"channels\":[\"ticker:BTC/USD\",\"book:BTC/USD\"]}");
        await().until(() -> hub.connections() == 1);
        Thread.sleep(300);

        // 20 trades per second for 3 seconds; ETH/USD is not subscribed.
        long start = System.nanoTime();
        for (int i = 0; i < 60; i++) {
            hub.publish(frame("ticker:BTC/USD", Frame.Kind.TICKER, i));
            hub.publish(frame("ticker:ETH/USD", Frame.Kind.TICKER, i));
            if (i % 4 == 0) {
                hub.publish(frame("book:BTC/USD", Frame.Kind.BOOK, i));
            }
            Thread.sleep(50);
        }
        double seconds = (System.nanoTime() - start) / 1e9;
        Thread.sleep(600);

        List<String> tickers = received.on("ticker:BTC/USD");
        // About 4 per second instead of 20, and the last trade is never lost.
        assertThat(tickers.size() / seconds).isBetween(3.0, 4.5);
        assertThat(tickers.getLast())
                .isEqualTo(frame("ticker:BTC/USD", Frame.Kind.TICKER, 59).json());
        assertThat(received.on("ticker:ETH/USD")).isEmpty();
        assertThat(received.on("book:BTC/USD").size() / seconds).isBetween(1.5, 2.5);
    }

    @Test
    void answersPingAndRejectsInvalidRequests() throws Exception {
        Received received = new Received();
        WebSocket webSocket = connect(tickets.issue("user-1").ticket(), received);

        send(webSocket, "{\"op\":\"ping\"}");
        send(webSocket, "{\"op\":\"subscribe\",\"channels\":[\"ticker:DOGE/USD\",\"bars:BTC/USD:1d\"]}");
        send(webSocket, "not json");

        await().atMost(Duration.ofSeconds(3)).until(() -> received.messages.size() >= 3);
        assertThat(received.messages)
                .containsExactly(
                        "{\"op\":\"pong\"}",
                        "{\"op\":\"error\",\"code\":\"INVALID_CHANNEL\",\"channels\":[\"ticker:DOGE/USD\",\"bars:BTC/USD:1d\"]}",
                        "{\"op\":\"error\",\"code\":\"INVALID_MESSAGE\"}");
    }

    @Test
    void forwardsPrivateNotificationsToAllConnectionsOfTheUserOnly() throws Exception {
        Received first = new Received();
        Received second = new Received();
        Received other = new Received();
        connect(tickets.issue("user-1").ticket(), first);
        connect(tickets.issue("user-1").ticket(), second);
        connect(tickets.issue("user-2").ticket(), other);
        await().until(() -> hub.connections() == 3);
        Thread.sleep(500);

        String message = "{\"ch\":\"user:orders\",\"data\":{\"orderId\":\"o-1\",\"status\":\"FILLED\"}}";
        redis.convertAndSend("push:user:user-1", message);
        redis.convertAndSend("push:user:user-1", "{\"ch\":\"ticker:BTC/USD\",\"data\":{}}");

        await().atMost(Duration.ofSeconds(3))
                .until(() -> first.messages.contains(message) && second.messages.contains(message));
        Thread.sleep(500);
        assertThat(first.messages).as("only user channels are forwarded").containsExactly(message);
        assertThat(other.messages).isEmpty();
    }

    @Test
    void closingAConnectionUnregistersIt() throws Exception {
        WebSocket webSocket = connect(tickets.issue("user-1").ticket(), new Received());
        await().until(() -> hub.connections() == 1);

        webSocket.sendClose(WebSocket.NORMAL_CLOSURE, "bye").join();

        await().atMost(Duration.ofSeconds(3)).until(() -> hub.connections() == 0);
    }
}
