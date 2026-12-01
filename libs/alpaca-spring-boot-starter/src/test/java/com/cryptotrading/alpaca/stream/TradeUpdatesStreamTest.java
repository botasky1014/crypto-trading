package com.cryptotrading.alpaca.stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.cryptotrading.alpaca.model.stream.TradeUpdate;
import com.cryptotrading.alpaca.model.stream.TradeUpdateEvent;
import com.cryptotrading.alpaca.model.trading.OrderStatus;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@ExtendWith(OutputCaptureExtension.class)
class TradeUpdatesStreamTest extends StreamTestSupport {

    private static final String ORDER = """
            {"id":"61e69015-8549-4bfd-b9c3-01e75843f47d","client_order_id":"ct-42","symbol":"BTC/USD",
             "asset_class":"crypto","side":"buy","type":"limit","time_in_force":"gtc","status":"%s",
             "qty":"0.002","filled_qty":"%s","filled_avg_price":"97000.5","limit_price":"97001",
             "created_at":"2026-12-02T09:30:00Z","updated_at":"2026-12-02T09:30:01Z"}""";

    private final JsonMapper json = JsonMapper.builder().build();
    private final List<TradeUpdate> updates = new CopyOnWriteArrayList<>();
    private TradeUpdatesStream stream;

    @AfterEach
    void stopStream() {
        if (stream != null) {
            stream.stop();
        }
    }

    private void start() {
        stream = new TradeUpdatesStream(properties, meters);
        stream.addListener(updates::add);
        stream.start();
    }

    private void awaitConnected() {
        await().atMost(Duration.ofSeconds(5)).until(() -> stream.state() == StreamState.CONNECTED);
    }

    @Test
    void authenticatesListensAndDecodesBinaryFrames(CapturedOutput output) {
        start();
        awaitConnected();

        JsonNode auth = json.readTree(server.receivedTradeUpdates.get(0));
        assertThat(auth.path("action").asString()).isEqualTo("auth");
        assertThat(auth.path("key").asString()).isEqualTo(FakeAlpacaStreamServer.KEY_ID);
        assertThat(json.readTree(server.receivedTradeUpdates.get(1)).toString())
                .isEqualTo("{\"action\":\"listen\",\"data\":{\"streams\":[\"trade_updates\"]}}");

        server.pushTradeUpdate("{\"stream\":\"trade_updates\",\"data\":{\"event\":\"new\",\"order\":"
                + ORDER.formatted("new", "0") + "}}");
        server.pushTradeUpdate("{\"stream\":\"trade_updates\",\"data\":{\"event\":\"fill\","
                + "\"execution_id\":\"ex-1\",\"timestamp\":\"2026-12-02T09:30:02.123456Z\",\"price\":\"97000.5\","
                + "\"qty\":\"0.002\",\"position_qty\":\"0.0519\",\"order\":" + ORDER.formatted("filled", "0.002")
                + "}}");
        await().atMost(Duration.ofSeconds(5)).until(() -> updates.size() == 2);

        assertThat(updates.getFirst().event()).isEqualTo(TradeUpdateEvent.NEW);
        TradeUpdate fill = updates.get(1);
        assertThat(fill.event()).isEqualTo(TradeUpdateEvent.FILL);
        assertThat(fill.eventName()).isEqualTo("fill");
        assertThat(fill.executionId()).isEqualTo("ex-1");
        assertThat(fill.timestamp()).isEqualTo(Instant.parse("2026-12-02T09:30:02.123456Z"));
        assertThat(fill.price()).isEqualTo(new BigDecimal("97000.5"));
        assertThat(fill.qty()).isEqualTo(new BigDecimal("0.002"));
        assertThat(fill.positionQty()).isEqualTo(new BigDecimal("0.0519"));
        assertThat(fill.order()).isNotNull();
        assertThat(fill.order().id()).isEqualTo(UUID.fromString("61e69015-8549-4bfd-b9c3-01e75843f47d"));
        assertThat(fill.order().clientOrderId()).isEqualTo("ct-42");
        assertThat(fill.order().status()).isEqualTo(OrderStatus.FILLED);
        assertThat(fill.order().filledQty()).isEqualTo(new BigDecimal("0.002"));
        assertThat(messages(TradeUpdatesStream.NAME, "fill")).isEqualTo(1);
        assertThat(output).doesNotContain(FakeAlpacaStreamServer.SECRET_KEY);
    }

    @Test
    void everyDocumentedEventIsMapped() {
        for (String name : List.of(
                "new",
                "fill",
                "partial_fill",
                "canceled",
                "expired",
                "done_for_day",
                "replaced",
                "accepted",
                "rejected",
                "pending_new",
                "stopped",
                "pending_cancel",
                "pending_replace",
                "calculated",
                "suspended",
                "order_replace_rejected",
                "order_cancel_rejected")) {
            assertThat(TradeUpdateEvent.of(name)).as(name).isNotEqualTo(TradeUpdateEvent.UNRECOGNIZED);
        }
        assertThat(TradeUpdateEvent.of("trade_bust")).isEqualTo(TradeUpdateEvent.UNRECOGNIZED);
        assertThat(TradeUpdateEvent.of("unrecognized")).isEqualTo(TradeUpdateEvent.UNRECOGNIZED);
    }

    @Test
    void unknownEventIsLoggedKeptAndDoesNotBreakTheStream(CapturedOutput output) {
        start();
        awaitConnected();
        String unknown = "{\"stream\":\"trade_updates\",\"data\":{\"event\":\"trade_bust\",\"order\":"
                + ORDER.formatted("some_new_status", "0") + ",\"extra\":{\"x\":1}}}";

        server.pushTradeUpdate(unknown);
        server.pushTradeUpdate("{\"stream\":\"trade_updates\",\"data\":{\"event\":\"canceled\",\"order\":"
                + ORDER.formatted("canceled", "0") + "}}");
        await().atMost(Duration.ofSeconds(5)).until(() -> updates.size() == 2);

        TradeUpdate bust = updates.getFirst();
        assertThat(bust.event()).isEqualTo(TradeUpdateEvent.UNRECOGNIZED);
        assertThat(bust.eventName()).isEqualTo("trade_bust");
        assertThat(bust.raw()).isEqualTo(unknown);
        assertThat(bust.order()).isNotNull();
        assertThat(bust.order().status()).isEqualTo(OrderStatus.UNRECOGNIZED);
        assertThat(updates.get(1).event()).isEqualTo(TradeUpdateEvent.CANCELED);
        assertThat(output).contains("Unknown trade update event 'trade_bust'");
        assertThat(messages(TradeUpdatesStream.NAME, "unrecognized")).isEqualTo(1);
        assertThat(stream.state()).isEqualTo(StreamState.CONNECTED);
    }

    @Test
    void unreadableOrderIsDeliveredWithTheRawMessage() {
        start();
        awaitConnected();

        server.pushTradeUpdate(
                "{\"stream\":\"trade_updates\",\"data\":{\"event\":\"fill\",\"order\":{\"id\":\"not-a-uuid\"}}}");
        await().atMost(Duration.ofSeconds(5)).until(() -> updates.size() == 1);

        assertThat(updates.getFirst().order()).isNull();
        assertThat(updates.getFirst().raw()).contains("not-a-uuid");
    }

    @Test
    void reconnectsAuthenticatesAndListensAgain() {
        start();
        awaitConnected();

        server.closeAll();
        await().atMost(Duration.ofSeconds(5)).until(() -> server.tradeUpdateConnections.get() == 2);
        awaitConnected();

        assertThat(server.receivedTradeUpdates).hasSize(4);
        assertThat(json.readTree(server.receivedTradeUpdates.get(3))
                        .path("action")
                        .asString())
                .isEqualTo("listen");
        assertThat(reconnects(TradeUpdatesStream.NAME, "closed")).isEqualTo(1);
    }

    @Test
    void unauthorizedKeepsRetrying() {
        properties.setKeyId("PKWRONG");
        start();

        await().atMost(Duration.ofSeconds(5)).until(() -> reconnects(TradeUpdatesStream.NAME, "auth_failed") >= 2);
        assertThat(stream.state()).isNotEqualTo(StreamState.CONNECTED);
        assertThat(stream.lastError()).contains("unauthorized");
    }

    @Test
    void quietTradeStreamStaysConnectedThanksToPings() throws InterruptedException {
        properties.getStreams().setIdleTimeout(Duration.ofSeconds(1));
        properties.getStreams().setPingInterval(Duration.ofMillis(200));
        start();
        awaitConnected();

        Thread.sleep(2_500);

        assertThat(stream.state()).isEqualTo(StreamState.CONNECTED);
        assertThat(server.tradeUpdateConnections.get()).isEqualTo(1);
    }

    @Test
    void serverErrorMessageIsLogged(CapturedOutput output) {
        start();
        awaitConnected();

        server.pushTradeUpdate("{\"action\":\"error\",\"data\":{\"error_message\":\"internal server error\"}}");

        await().atMost(Duration.ofSeconds(5))
                .until(() -> output.toString().contains("Alpaca trade updates stream error: internal server error"));
    }
}
