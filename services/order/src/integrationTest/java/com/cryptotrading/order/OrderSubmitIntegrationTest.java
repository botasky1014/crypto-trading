package com.cryptotrading.order;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import com.cryptotrading.alpaca.client.AlpacaTradingApi;
import com.cryptotrading.alpaca.error.AlpacaNotFoundException;
import com.cryptotrading.events.order.OrderEvent;
import com.cryptotrading.order.mapper.OrderMapper;
import com.cryptotrading.order.model.entity.Order;
import com.cryptotrading.order.model.enums.OrderSide;
import com.cryptotrading.order.model.enums.OrderSource;
import com.cryptotrading.order.model.enums.OrderType;
import com.cryptotrading.order.model.enums.TimeInForce;
import com.cryptotrading.order.statemachine.OrderStatus;
import com.redis.testcontainers.RedisContainer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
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
 * The submit half of the Saga (design.md 5.3.2, P5-T04) against alpaca-mock in its own process, real PostgreSQL and
 * Redis (rate limiter): FUNDS_FROZEN orders with a submit message are picked up by the dispatcher of the running
 * service. No Kafka: the order events stay in the outbox table, where the tests read them.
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
            // Two orders per user and minute, so the third waits for a token.
            "alpaca.rate-limit.user-capacity=2",
            // Shorter than the delay fault: the POST times out while the mock still takes the order.
            "alpaca.timeouts.order=1s",
            "order.submit.poll-interval=50ms"
        })
class OrderSubmitIntegrationTest {

    static final Duration WAIT = Duration.ofSeconds(15);

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(
            DockerImageName.parse("timescale/timescaledb:2.32.1-pg18").asCompatibleSubstituteFor("postgres"));

    @Container
    @ServiceConnection
    static final RedisContainer REDIS = new RedisContainer(DockerImageName.parse("redis:8.8.4-alpine"));

    @DynamicPropertySource
    static void collaborators(DynamicPropertyRegistry registry) {
        AlpacaMockProcess.register(registry);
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

    @MockitoBean
    JwtDecoder jwtDecoder;

    static final UUID KEY = UUID.fromString("5e1f0000-0000-4000-8000-000000000006");

    @BeforeEach
    void setUp() {
        AlpacaMockProcess.reset();
        jdbc.execute("TRUNCATE submit_outbox, order_idempotency, order_fill, outbox, orders CASCADE");
        redis.getConnectionFactory().getConnection().serverCommands().flushAll();
    }

    /** A limit buy far below the market (it rests at the mock) that passed risk and the freeze. */
    long frozenOrder(String userId, OrderStatus status) {
        long id = orders.nextId();
        Order order = new Order();
        order.setId(id);
        order.setClientOrderId(Order.clientOrderId(id));
        order.setUserId(userId);
        order.setSymbol("BTC/USD");
        order.setSource(OrderSource.MANUAL);
        order.setType(OrderType.LIMIT);
        order.setSide(OrderSide.BUY);
        order.setTif(TimeInForce.GTC);
        order.setQty(new BigDecimal("0.001"));
        order.setLimitPrice(new BigDecimal("20000"));
        order.setStatus(status);
        order.setFilledQty(BigDecimal.ZERO);
        order.setIdempotencyKey(KEY);
        orders.insert(order);
        jdbc.update("INSERT INTO submit_outbox (order_id) VALUES (?)", id);
        return id;
    }

    String status(long id) {
        return jdbc.queryForObject("SELECT status FROM orders WHERE id = ?", String.class, id);
    }

    Map<String, Object> message(long id) {
        return jdbc.queryForMap("SELECT status, attempts, last_error FROM submit_outbox WHERE order_id = ?", id);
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

    @Test
    void aFrozenOrderIsAcceptedByAlpacaAndAnnounced() {
        long id = frozenOrder("alice", OrderStatus.FUNDS_FROZEN);

        await().atMost(WAIT).until(() -> status(id).equals("ACCEPTED"));

        com.cryptotrading.alpaca.model.trading.Order atAlpaca = alpaca.getOrderByClientOrderId("ct-" + id);
        assertThat(atAlpaca.qty()).isEqualByComparingTo("0.001");
        assertThat(atAlpaca.limitPrice()).isEqualByComparingTo("20000");
        assertThat(jdbc.queryForObject("SELECT alpaca_order_id FROM orders WHERE id = ?", String.class, id))
                .isEqualTo(atAlpaca.id().toString());
        assertThat(message(id)).containsEntry("status", "SENT").containsEntry("attempts", 1);
        assertThat(events()).singleElement().satisfies(event -> {
            assertThat(event.getEventType()).isEqualTo("OrderAccepted");
            assertThat(event.getOrderId()).isEqualTo(id);
            assertThat(event.getUserId()).isEqualTo("alice");
            assertThat(event.getStatus()).isEqualTo("ACCEPTED");
            assertThat(event.getAlpacaOrderId()).isEqualTo(atAlpaca.id().toString());
            assertThat(event.getQty()).isEqualByComparingTo("0.001");
            assertThat(event.getFilledQty()).isEqualByComparingTo("0");
            assertThat(event.getRejectReason()).isNull();
            // P7-T06: a strategy recognizes the fills of its own signals by the key.
            assertThat(event.getIdempotencyKey()).isEqualTo(KEY.toString());
        });
        assertThat(jdbc.queryForObject("SELECT msg_key FROM outbox WHERE topic = 'order.events'", String.class))
                .isEqualTo("alice");
    }

    @Test
    void anOrderAlpacaRefusesIsRejectedAndAnnounced() {
        AlpacaMockProcess.post("/admin/faults", "{\"reject_rate\":1.0}");
        long id = frozenOrder("bob", OrderStatus.FUNDS_FROZEN);

        await().atMost(WAIT).until(() -> status(id).equals("REJECTED"));

        assertThat(jdbc.queryForObject("SELECT reject_reason FROM orders WHERE id = ?", String.class, id))
                .isEqualTo("ALPACA_403");
        assertThat(message(id)).containsEntry("status", "SENT");
        assertThat(events()).singleElement().satisfies(event -> {
            assertThat(event.getEventType()).isEqualTo("OrderRejected");
            assertThat(event.getStatus()).isEqualTo("REJECTED");
            assertThat(event.getRejectReason()).isEqualTo("ALPACA_403");
            assertThat(event.getAlpacaOrderId()).isNull();
        });
        assertThatThrownBy(() -> alpaca.getOrderByClientOrderId("ct-" + id))
                .isInstanceOf(AlpacaNotFoundException.class);
    }

    @Test
    void aTimeoutLeavesTheOrderUnknownAfterExactlyOnePost() {
        AlpacaMockProcess.post("/admin/faults", "{\"delay_ms\":2000}");
        long id = frozenOrder("carol", OrderStatus.FUNDS_FROZEN);

        await().atMost(WAIT).until(() -> status(id).equals("UNKNOWN"));

        assertThat(message(id)).containsEntry("status", "SENT").containsEntry("attempts", 1);
        assertThat(events()).isEmpty();
        // The mock took the order anyway: only the recovery job (P5-T07) may find out, nobody posts it again.
        AlpacaMockProcess.post("/admin/faults", "{}");
        await().atMost(WAIT)
                .ignoreExceptions()
                .untilAsserted(() -> assertThat(
                                alpaca.getOrderByClientOrderId("ct-" + id).qty())
                        .isEqualByComparingTo("0.001"));
        assertThat(status(id)).isEqualTo("UNKNOWN");
    }

    @Test
    void withoutATokenAnOrderWaitsAndIsNotLost() {
        long first = frozenOrder("dave", OrderStatus.FUNDS_FROZEN);
        long second = frozenOrder("dave", OrderStatus.FUNDS_FROZEN);
        long third = frozenOrder("dave", OrderStatus.FUNDS_FROZEN);

        await().atMost(WAIT)
                .until(() -> status(first).equals("ACCEPTED") && status(second).equals("ACCEPTED"));
        await().atMost(WAIT).until(() -> message(third).get("last_error") != null);

        assertThat(status(third)).isEqualTo("FUNDS_FROZEN");
        assertThat(message(third))
                .containsEntry("status", "PENDING")
                .containsEntry("attempts", 0)
                .satisfies(m -> assertThat(String.valueOf(m.get("last_error"))).contains("no Alpaca token (USER)"));
        // Another user is not held up by dave's bucket.
        long other = frozenOrder("erin", OrderStatus.FUNDS_FROZEN);
        await().atMost(WAIT).until(() -> status(other).equals("ACCEPTED"));

        // Tokens again (bucket refilled), and the waiting message is due: it is submitted.
        redis.delete("alpaca:rl:user:dave");
        jdbc.update("UPDATE submit_outbox SET next_attempt_at = now() WHERE order_id = ?", third);
        await().atMost(WAIT).until(() -> status(third).equals("ACCEPTED"));
        assertThat(message(third)).containsEntry("attempts", 1);
    }

    /**
     * Key scenario 12, order side (design.md 13, P5-T10): user A queues six orders, more than A's Alpaca bucket holds
     * (two), and only then user B queues two (what B's own bucket holds). A's bucket is empty, so four of A's orders
     * wait in submit_outbox (not sent, attempts 0) while both of B's, queued behind them, reach Alpaca. risk's R05 side is risk's
     * RiskGrpcIntegrationTest.
     */
    @Test
    void oneUsersEmptyBucketDoesNotHoldBackAnotherUser() {
        List<Long> flood = java.util.stream.IntStream.range(0, 6)
                .mapToObj(i -> frozenOrder("frank", OrderStatus.FUNDS_FROZEN))
                .toList();
        List<Long> quiet = java.util.stream.IntStream.range(0, 2)
                .mapToObj(i -> frozenOrder("heidi", OrderStatus.FUNDS_FROZEN))
                .toList();

        await().atMost(WAIT)
                .until(() -> quiet.stream().allMatch(id -> status(id).equals("ACCEPTED")));
        await().atMost(WAIT)
                .until(() -> flood.stream()
                                .filter(id -> message(id).get("last_error") != null)
                                .count()
                        == 4);

        assertThat(flood.stream().filter(id -> status(id).equals("ACCEPTED"))).hasSize(2);
        assertThat(flood.stream().filter(id -> !status(id).equals("ACCEPTED")))
                .hasSize(4)
                .allSatisfy(id -> {
                    assertThat(status(id)).isEqualTo("FUNDS_FROZEN");
                    assertThat(message(id))
                            .containsEntry("status", "PENDING")
                            .containsEntry("attempts", 0)
                            .satisfies(m -> assertThat(String.valueOf(m.get("last_error")))
                                    .contains("no Alpaca token (USER)"));
                });
        assertThat(quiet).allSatisfy(id -> assertThat(message(id)).containsEntry("attempts", 1));
    }

    @Test
    void anOrderFoundSubmittingIsMadeUnknownWithoutAPost() {
        // As if an instance died between SUBMITTING and writing the outcome.
        long id = frozenOrder("frank", OrderStatus.SUBMITTING);

        await().atMost(WAIT).until(() -> status(id).equals("UNKNOWN"));

        assertThat(message(id)).containsEntry("status", "SENT").containsEntry("attempts", 0);
        assertThatThrownBy(() -> alpaca.getOrderByClientOrderId("ct-" + id))
                .isInstanceOf(AlpacaNotFoundException.class);
    }

    @Test
    void anOrderNoLongerFrozenIsNotSubmitted() {
        long id = frozenOrder("grace", OrderStatus.REJECTED_LOCAL);

        await().atMost(WAIT).until(() -> "SENT".equals(message(id).get("status")));

        assertThat(status(id)).isEqualTo("REJECTED_LOCAL");
        assertThat(Objects.toString(message(id).get("last_error"))).isEqualTo("order is REJECTED_LOCAL");
        assertThat(events()).isEmpty();
    }
}
