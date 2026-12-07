package com.cryptotrading.order;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.cryptotrading.alpaca.client.AlpacaTradingApi;
import com.cryptotrading.alpaca.model.stream.TradeUpdate;
import com.cryptotrading.alpaca.model.stream.TradeUpdateEvent;
import com.cryptotrading.alpaca.stream.StreamState;
import com.cryptotrading.alpaca.stream.TradeUpdatesStream;
import com.cryptotrading.common.leader.LeaderState;
import com.cryptotrading.events.order.OrderEvent;
import com.cryptotrading.order.mapper.OrderMapper;
import com.cryptotrading.order.model.entity.Order;
import com.cryptotrading.order.model.enums.OrderSide;
import com.cryptotrading.order.model.enums.OrderSource;
import com.cryptotrading.order.model.enums.OrderType;
import com.cryptotrading.order.model.enums.TimeInForce;
import com.cryptotrading.order.model.enums.TradeUpdateOutcome;
import com.cryptotrading.order.service.TradeUpdateService;
import com.cryptotrading.order.statemachine.OrderStatus;
import com.redis.testcontainers.RedisContainer;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * Trade updates (design.md 5.3.5, P5-T06): the leader connects to alpaca-mock's trade updates stream and moves the
 * orders forward. Key scenario 2 with the mock's duplicate and reorder faults, and the edge cases of the update
 * handling with updates built here (repeated, out of order, before the submit response, foreign orders). No Kafka:
 * the order events stay in the outbox table.
 */
@SpringBootTest
@Testcontainers
@TestPropertySource(
        locations = "classpath:no-nacos.properties",
        properties = {
            "spring.flyway.create-schemas=true",
            // The recovery jobs (P5-T07) would resolve what these tests leave UNKNOWN; OrderRecoveryIntegrationTest.
            "order.recovery.enabled=false",
            "crypto-trading.outbox.enabled=false",
            "spring.kafka.bootstrap-servers=localhost:1",
            "apicurio.registry.url=http://localhost:1/apis/registry/v3",
            "spring.grpc.client.channel.risk.target=static://127.0.0.1:1",
            "order.submit.poll-interval=50ms"
        })
class TradeUpdatesIntegrationTest {

    static final Duration WAIT = Duration.ofSeconds(20);

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(
            DockerImageName.parse("timescale/timescaledb:2.32.1-pg18").asCompatibleSubstituteFor("postgres"));

    @Container
    @ServiceConnection
    static final RedisContainer REDIS = new RedisContainer(DockerImageName.parse("redis:8.8.4-alpine"));

    @DynamicPropertySource
    static void collaborators(DynamicPropertyRegistry registry) {
        AlpacaMockProcess.registerTradeUpdates(registry);
        LedgerFreezeStub.register(registry);
    }

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    OrderMapper orders;

    @Autowired
    StringRedisTemplate redis;

    @Autowired
    AlpacaTradingApi alpaca;

    @Autowired
    TradeUpdatesStream stream;

    @Autowired
    LeaderState leader;

    @Autowired
    TradeUpdateService tradeUpdates;

    @Autowired
    MeterRegistry meters;

    @MockitoBean
    JwtDecoder jwtDecoder;

    @BeforeEach
    void setUp() {
        AlpacaMockProcess.reset();
        jdbc.execute("TRUNCATE submit_outbox, order_idempotency, order_fill, outbox, orders CASCADE");
        redis.getConnectionFactory().getConnection().serverCommands().flushAll();
        // The only instance: it becomes leader and holds the connection.
        await().atMost(WAIT).until(() -> leader.isLeader() && stream.state() == StreamState.CONNECTED);
    }

    @Test
    void repeatedAndReorderedTradeUpdatesEndInTheRightState() {
        // Key scenario 2 (design.md 13): every update is sent twice, and each held back until the next one is
        // sent. So the order sees new, pending_new, new, then fill (0.006) before partial_fill (0.004), then fill.
        double staleFills = counter("fill", TradeUpdateOutcome.STALE);
        double staleNews = counter("new", TradeUpdateOutcome.STALE);
        AlpacaMockProcess.post("/admin/faults", "{\"duplicate_rate\":1.0,\"reorder_rate\":1.0}");
        orderBook("[{\"p\":49000,\"s\":1}]", "[{\"p\":50000,\"s\":0.004}]");
        long id = order(OrderStatus.FUNDS_FROZEN, "0.01", "50000");
        jdbc.update("INSERT INTO submit_outbox (order_id) VALUES (?)", id);

        // 0.004 filled on arrival (the partial_fill is held back), 0.006 rests at 50,000.
        await().atMost(WAIT)
                .until(
                        () -> alpaca.getOrderByClientOrderId("ct-" + id).filledQty(),
                        filled -> filled != null && filled.compareTo(new BigDecimal("0.004")) == 0);
        await().atMost(WAIT).until(() -> status(id).equals("ACCEPTED"));
        // The asks move through the limit: the rest fills at the limit price.
        orderBook("[{\"p\":49000,\"s\":1}]", "[{\"p\":49990,\"s\":1}]");

        await().atMost(WAIT).until(() -> count(id) == 2 && status(id).equals("FILLED"));
        await().atMost(WAIT).until(() -> counter("fill", TradeUpdateOutcome.STALE) > staleFills);

        Map<String, Object> order = row(id);
        assertThat((BigDecimal) order.get("filled_qty")).isEqualByComparingTo("0.01");
        assertThat((BigDecimal) order.get("avg_fill_price")).isEqualByComparingTo("50000");
        assertThat(jdbc.queryForList("SELECT qty FROM order_fill WHERE order_id = ? ORDER BY id", BigDecimal.class, id))
                .usingElementComparator(BigDecimal::compareTo)
                .containsExactly(new BigDecimal("0.006"), new BigDecimal("0.004"));
        List<OrderEvent> events = events();
        assertThat(events)
                .extracting(OrderEvent::getEventType)
                .containsExactly("OrderAccepted", "OrderFilled", "OrderFilled");
        // What ledger needs to book both fills and release the rest only then (P5-T05, decided 2026-12-08).
        assertThat(events.get(1).getFillQty()).isEqualByComparingTo("0.006");
        assertThat(events.get(1).getFillPrice()).isEqualByComparingTo("50000");
        assertThat(events.get(1).getStatus()).isEqualTo("FILLED");
        assertThat(events.get(1).getFilledQty()).isEqualByComparingTo("0.01");
        assertThat(events.get(2).getFillQty()).isEqualByComparingTo("0.004");
        assertThat(events.get(2).getStatus()).isEqualTo("FILLED");
        assertThat(events.get(2).getFilledQty()).isEqualByComparingTo("0.01");
        assertThat(counter("new", TradeUpdateOutcome.STALE))
                .as("the repeated new")
                .isGreaterThan(staleNews);
    }

    @Test
    void aFillBeforeTheSubmitResponseAcceptsTheOrderFirst() {
        long id = order(OrderStatus.SUBMITTING, "0.01", "50000");

        assertThat(tradeUpdates.handle(update(id, TradeUpdateEvent.FILL, "e1", "0.01", "50000", "0.01")))
                .isEqualTo(TradeUpdateOutcome.APPLIED);

        assertThat(status(id)).isEqualTo("FILLED");
        assertThat(row(id).get("alpaca_order_id")).isNotNull();
        assertThat(events()).extracting(OrderEvent::getEventType).containsExactly("OrderAccepted", "OrderFilled");
    }

    @Test
    void aRepeatedFillIsRecordedOnce() {
        long id = order(OrderStatus.ACCEPTED, "0.01", "50000");
        TradeUpdate partial = update(id, TradeUpdateEvent.PARTIAL_FILL, "e1", "0.004", "50000", "0.004");

        assertThat(tradeUpdates.handle(partial)).isEqualTo(TradeUpdateOutcome.APPLIED);
        assertThat(tradeUpdates.handle(partial)).isEqualTo(TradeUpdateOutcome.STALE);

        assertThat(status(id)).isEqualTo("PARTIALLY_FILLED");
        assertThat(count(id)).isEqualTo(1);
        assertThat(events()).extracting(OrderEvent::getEventType).containsExactly("OrderFilled");
    }

    @Test
    void anOlderPartialFillIsRecordedButDoesNotLowerTheCumulativeFill() {
        long id = order(OrderStatus.ACCEPTED, "0.01", "50000");

        tradeUpdates.handle(update(id, TradeUpdateEvent.PARTIAL_FILL, "e2", "0.002", "50000", "0.006"));
        tradeUpdates.handle(update(id, TradeUpdateEvent.PARTIAL_FILL, "e1", "0.004", "50000", "0.004"));

        assertThat(status(id)).isEqualTo("PARTIALLY_FILLED");
        assertThat((BigDecimal) row(id).get("filled_qty")).isEqualByComparingTo("0.006");
        assertThat(count(id)).isEqualTo(2);
        assertThat(events())
                .extracting(OrderEvent::getFillQty)
                .usingElementComparator(BigDecimal::compareTo)
                .containsExactly(new BigDecimal("0.002"), new BigDecimal("0.004"));
    }

    @Test
    void aCancelReportedBeforeItsPartialFill() {
        long id = order(OrderStatus.ACCEPTED, "0.01", "50000");

        tradeUpdates.handle(update(id, TradeUpdateEvent.CANCELED, null, null, "50000", "0.004"));
        tradeUpdates.handle(update(id, TradeUpdateEvent.PARTIAL_FILL, "e1", "0.004", "50000", "0.004"));

        assertThat(status(id)).isEqualTo("CANCELED");
        assertThat((BigDecimal) row(id).get("filled_qty")).isEqualByComparingTo("0.004");
        assertThat(count(id)).isEqualTo(1);
        List<OrderEvent> events = events();
        assertThat(events).extracting(OrderEvent::getEventType).containsExactly("OrderCanceled", "OrderFilled");
        assertThat(events).allSatisfy(event -> {
            assertThat(event.getStatus()).isEqualTo("CANCELED");
            assertThat(event.getFilledQty()).isEqualByComparingTo("0.004");
        });
    }

    @Test
    void aPartialFillAfterACancelRequestOnlyRaisesTheFill() {
        long id = order(OrderStatus.CANCEL_REQUESTED, "0.01", "50000");

        assertThat(tradeUpdates.handle(update(id, TradeUpdateEvent.PARTIAL_FILL, "e1", "0.004", "50000", "0.004")))
                .isEqualTo(TradeUpdateOutcome.APPLIED);

        assertThat(status(id)).isEqualTo("CANCEL_REQUESTED");
        assertThat((BigDecimal) row(id).get("filled_qty")).isEqualByComparingTo("0.004");
        assertThat(events()).singleElement().satisfies(event -> {
            assertThat(event.getEventType()).isEqualTo("OrderFilled");
            assertThat(event.getStatus()).isEqualTo("CANCEL_REQUESTED");
        });
    }

    @Test
    void aLateNewChangesNothing() {
        long id = order(OrderStatus.ACCEPTED, "0.01", "50000");
        tradeUpdates.handle(update(id, TradeUpdateEvent.FILL, "e1", "0.01", "50000", "0.01"));

        assertThat(tradeUpdates.handle(update(id, TradeUpdateEvent.NEW, null, null, null, "0")))
                .isEqualTo(TradeUpdateOutcome.STALE);

        assertThat(status(id)).isEqualTo("FILLED");
        assertThat(events()).extracting(OrderEvent::getEventType).containsExactly("OrderFilled");
    }

    @Test
    void aRejectionOnTheStreamRejectsASubmittingOrder() {
        long id = order(OrderStatus.SUBMITTING, "0.01", "50000");

        tradeUpdates.handle(update(id, TradeUpdateEvent.REJECTED, null, null, null, "0"));

        assertThat(status(id)).isEqualTo("REJECTED");
        assertThat(row(id).get("reject_reason")).isEqualTo("ALPACA_REJECTED");
        assertThat(events()).singleElement().satisfies(event -> {
            assertThat(event.getEventType()).isEqualTo("OrderRejected");
            assertThat(event.getRejectReason()).isEqualTo("ALPACA_REJECTED");
        });
    }

    @Test
    void foreignUnknownAndUninterestingUpdatesChangeNothing() {
        long id = order(OrderStatus.ACCEPTED, "0.01", "50000");

        assertThat(tradeUpdates.handle(update("web-" + id, TradeUpdateEvent.FILL, "e1", "0.01", "50000", "0.01")))
                .isEqualTo(TradeUpdateOutcome.FOREIGN);
        assertThat(tradeUpdates.handle(update("ct-abc", TradeUpdateEvent.FILL, "e2", "0.01", "50000", "0.01")))
                .isEqualTo(TradeUpdateOutcome.FOREIGN);
        assertThat(tradeUpdates.handle(
                        update("ct-" + (id + 1000), TradeUpdateEvent.FILL, "e3", "0.01", "50000", "0.01")))
                .isEqualTo(TradeUpdateOutcome.UNKNOWN_ORDER);
        assertThat(tradeUpdates.handle(update(id, TradeUpdateEvent.PENDING_NEW, null, null, null, "0")))
                .isEqualTo(TradeUpdateOutcome.IGNORED);

        assertThat(status(id)).isEqualTo("ACCEPTED");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM order_fill", Long.class))
                .isZero();
        assertThat(events()).isEmpty();
    }

    /** A limit buy of BTC/USD in the given status. */
    long order(OrderStatus status, String qty, String limitPrice) {
        long id = orders.nextId();
        Order order = new Order();
        order.setId(id);
        order.setClientOrderId(Order.clientOrderId(id));
        order.setUserId("alice");
        order.setSymbol("BTC/USD");
        order.setSource(OrderSource.MANUAL);
        order.setType(OrderType.LIMIT);
        order.setSide(OrderSide.BUY);
        order.setTif(TimeInForce.GTC);
        order.setQty(new BigDecimal(qty));
        order.setLimitPrice(new BigDecimal(limitPrice));
        order.setStatus(status);
        order.setFilledQty(BigDecimal.ZERO);
        orders.insert(order);
        return id;
    }

    static TradeUpdate update(
            long orderId,
            TradeUpdateEvent event,
            @Nullable String executionId,
            @Nullable String qty,
            @Nullable String price,
            String cumulativeQty) {
        return update(Order.clientOrderId(orderId), event, executionId, qty, price, cumulativeQty);
    }

    /** A trade update of a 0.01 BTC limit buy at 50,000 as the starter reads it. */
    static TradeUpdate update(
            String clientOrderId,
            TradeUpdateEvent event,
            @Nullable String executionId,
            @Nullable String qty,
            @Nullable String price,
            String cumulativeQty) {
        BigDecimal cumulative = new BigDecimal(cumulativeQty);
        var order = new com.cryptotrading.alpaca.model.trading.Order(
                UUID.nameUUIDFromBytes(clientOrderId.getBytes(java.nio.charset.StandardCharsets.UTF_8)),
                clientOrderId,
                "BTC/USD",
                "crypto",
                com.cryptotrading.alpaca.model.trading.OrderSide.BUY,
                com.cryptotrading.alpaca.model.trading.OrderType.LIMIT,
                com.cryptotrading.alpaca.model.trading.TimeInForce.GTC,
                com.cryptotrading.alpaca.model.trading.OrderStatus.NEW,
                new BigDecimal("0.01"),
                null,
                cumulative,
                cumulative.signum() == 0 ? null : new BigDecimal("50000"),
                new BigDecimal("50000"),
                Instant.now(),
                Instant.now(),
                Instant.now(),
                null,
                null,
                null,
                null);
        String name = event.name().toLowerCase(java.util.Locale.ROOT);
        return new TradeUpdate(
                event,
                name,
                order,
                Instant.now(),
                executionId,
                price == null ? null : new BigDecimal(price),
                qty == null ? null : new BigDecimal(qty),
                null,
                "{\"event\":\"" + name + "\"}");
    }

    void orderBook(String bids, String asks) {
        AlpacaMockProcess.post(
                "/admin/orderbooks", "{\"symbol\":\"BTC/USD\",\"bids\":" + bids + ",\"asks\":" + asks + "}");
    }

    String status(long id) {
        return jdbc.queryForObject("SELECT status FROM orders WHERE id = ?", String.class, id);
    }

    Map<String, Object> row(long id) {
        return jdbc.queryForMap("SELECT * FROM orders WHERE id = ?", id);
    }

    long count(long id) {
        return jdbc.queryForObject("SELECT count(*) FROM order_fill WHERE order_id = ?", Long.class, id);
    }

    double counter(String event, TradeUpdateOutcome outcome) {
        Counter counter = meters.find("order.trade.updates")
                .tag("event", event)
                .tag("outcome", outcome.name().toLowerCase(java.util.Locale.ROOT))
                .counter();
        return counter == null ? 0 : counter.count();
    }

    List<OrderEvent> events() {
        return jdbc.query("SELECT payload FROM outbox WHERE topic = 'order.events' ORDER BY id", (rs, row) -> {
            try {
                return OrderEvent.getDecoder().decode(rs.getBytes("payload"));
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        });
    }
}
