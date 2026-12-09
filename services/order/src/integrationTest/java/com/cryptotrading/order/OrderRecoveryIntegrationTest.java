package com.cryptotrading.order;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.cryptotrading.events.audit.AuditEvent;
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
import java.util.regex.Pattern;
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
 * UNKNOWN recovery, the open orders poll and stuck NEW orders (design.md 5.3.4, 5.3.5; P5-T07) in the running
 * service, against alpaca-mock in its own process. The trade updates stream is not connected (as if the reports
 * were lost): only the jobs bring the orders up to Alpaca's state. Scenario 1 of design.md 13.3.
 */
@SpringBootTest
@Testcontainers
@TestPropertySource(
        locations = "classpath:no-nacos.properties",
        properties = {
            "spring.flyway.create-schemas=true",
            "crypto-trading.outbox.enabled=false",
            "spring.kafka.bootstrap-servers=localhost:1",
            "apicurio.registry.url=http://localhost:1/apis/registry/v3",
            "spring.grpc.client.channel.risk.target=static://127.0.0.1:1",
            // Shorter than the delay fault: the POST times out while the mock still takes the order.
            "alpaca.timeouts.order=1s",
            "order.submit.poll-interval=50ms",
            "order.recovery.unknown-interval=300ms",
            "order.recovery.unknown-after=1s",
            "order.recovery.poll-interval=300ms",
            "order.recovery.poll-quiet=1s",
            "order.recovery.stuck-new-after=2s",
            "order.recovery.gauge-interval=200ms"
        })
class OrderRecoveryIntegrationTest {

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
        AlpacaMockProcess.register(registry);
        LedgerFreezeStub.register(registry);
    }

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    OrderMapper orders;

    @Autowired
    StringRedisTemplate redis;

    @MockitoBean
    JwtDecoder jwtDecoder;

    @BeforeEach
    void setUp() {
        AlpacaMockProcess.reset();
        LedgerFreezeStub.reset();
        jdbc.execute("TRUNCATE submit_outbox, order_idempotency, order_fill, outbox, audit_outbox, orders CASCADE");
        jdbc.update("UPDATE shedlock SET lock_until = locked_at");
        redis.getConnectionFactory().getConnection().serverCommands().flushAll();
    }

    /** A limit buy of 0.001 BTC at 20000 (rests at the mock until the book crosses it). */
    long order(String userId, OrderStatus status, boolean withSubmitMessage) {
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
        orders.insert(order);
        if (withSubmitMessage) {
            jdbc.update("INSERT INTO submit_outbox (order_id) VALUES (?)", id);
        }
        return id;
    }

    void age(long id, Duration by) {
        jdbc.update(
                "UPDATE orders SET updated_at = now() - ? * interval '1 millisecond' WHERE id = ?", by.toMillis(), id);
    }

    String status(long id) {
        return jdbc.queryForObject("SELECT status FROM orders WHERE id = ?", String.class, id);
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

    /** How many orders the mock holds with the client_order_id. */
    static int ordersAtAlpaca(long id) {
        String all = AlpacaMockProcess.get("/v2/orders?status=all&limit=500");
        return (int) Pattern.compile("\"client_order_id\"\\s*:\\s*\"ct-" + id + "\"")
                .matcher(all)
                .results()
                .count();
    }

    static void asks(String price, String size) {
        AlpacaMockProcess.post("/admin/orderbooks", """
                {"symbol":"BTC/USD","bids":[{"p":19000,"s":1}],"asks":[{"p":%s,"s":%s}]}
                """.formatted(price, size));
    }

    @Test
    void scenario1TimedOutOrderIsFoundAndAcceptedWithASingleOrderAtAlpaca() {
        AlpacaMockProcess.post("/admin/faults", "{\"delay_ms\":2000}");
        long id = order("alice", OrderStatus.FUNDS_FROZEN, true);

        await().atMost(WAIT).until(() -> status(id).equals("UNKNOWN"));
        // order_unknown_current sees it while it is UNKNOWN.
        AlpacaMockProcess.post("/admin/faults", "{}");

        await().atMost(WAIT).until(() -> status(id).equals("ACCEPTED"));

        assertThat(ordersAtAlpaca(id)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT attempts FROM submit_outbox WHERE order_id = ?", Integer.class, id))
                .isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT alpaca_order_id FROM orders WHERE id = ?", String.class, id))
                .isNotBlank();
        assertThat(events()).singleElement().satisfies(event -> {
            assertThat(event.getEventType()).isEqualTo("OrderAccepted");
            assertThat(event.getStatus()).isEqualTo("ACCEPTED");
        });
        // P6-T04: the recovery job's change of the UNKNOWN order.
        assertThat(recoverRecords(id)).singleElement().satisfies(event -> {
            assertThat(event.getActorType()).isEqualTo("SYSTEM");
            assertThat(event.getActorId()).isEqualTo("system:order-recovery");
            assertThat(event.getReason()).isEqualTo("found at Alpaca: NEW");
            assertThat(event.getBefore()).contains("\"status\":\"UNKNOWN\"");
            assertThat(event.getAfter()).contains("\"status\":\"ACCEPTED\"");
        });
    }

    private List<AuditEvent> recoverRecords(long id) {
        return AuditRecords.of(jdbc, "ORDER", Long.toString(id)).stream()
                .filter(e -> e.getAction().equals("ORDER_RECOVER"))
                .toList();
    }

    @Test
    void anUnknownOrderAlpacaDoesNotHaveIsResubmittedWithTheSameClientOrderId() {
        // As if the POST never reached Alpaca (429, open circuit, connection refused).
        long id = order("bob", OrderStatus.UNKNOWN, true);
        jdbc.update("UPDATE submit_outbox SET status = 'SENT', sent_at = now(), attempts = 1 WHERE order_id = ?", id);
        age(id, Duration.ofSeconds(10));

        await().atMost(WAIT).until(() -> status(id).equals("ACCEPTED"));

        assertThat(ordersAtAlpaca(id)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT attempts FROM submit_outbox WHERE order_id = ?", Integer.class, id))
                .isEqualTo(2);
        assertThat(events()).extracting(OrderEvent::getEventType).containsExactly("OrderAccepted");
        assertThat(recoverRecords(id)).singleElement().satisfies(event -> {
            assertThat(event.getResult()).isEqualTo("SUCCESS");
            assertThat(event.getReason()).isEqualTo("not found at Alpaca, resubmitted");
            assertThat(event.getBefore()).contains("\"status\":\"UNKNOWN\"");
            assertThat(event.getAfter()).contains("\"status\":\"SUBMITTING\"");
        });
    }

    @Test
    void theOpenOrdersPollRecordsTheFillsTheTradeUpdatesMissed() {
        long id = order("carol", OrderStatus.FUNDS_FROZEN, true);
        await().atMost(WAIT).until(() -> status(id).equals("ACCEPTED"));

        // The book crosses the limit: 0.0004 fills at Alpaca, no trade update arrives here.
        asks("19500", "0.0004");
        await().atMost(WAIT).until(() -> status(id).equals("PARTIALLY_FILLED"));
        // Then the rest.
        asks("19500", "1");
        await().atMost(WAIT).until(() -> status(id).equals("FILLED"));

        assertThat(jdbc.queryForObject("SELECT filled_qty FROM orders WHERE id = ?", BigDecimal.class, id))
                .isEqualByComparingTo("0.001");
        List<Map<String, Object>> fills =
                jdbc.queryForList("SELECT execution_id, qty, price FROM order_fill WHERE order_id = ? ORDER BY id", id);
        assertThat(fills).hasSize(2);
        assertThat(fills.get(0).get("execution_id")).isEqualTo("recovered-" + id + "-0.0004");
        assertThat((BigDecimal) fills.get(0).get("qty")).isEqualByComparingTo("0.0004");
        assertThat((BigDecimal) fills.get(0).get("price")).isEqualByComparingTo("20000");
        assertThat(fills.get(1).get("execution_id")).isEqualTo("recovered-" + id + "-0.001");
        assertThat((BigDecimal) fills.get(1).get("qty")).isEqualByComparingTo("0.0006");
        assertThat((BigDecimal) fills.get(1).get("price")).isEqualByComparingTo("20000");

        List<OrderEvent> events = events();
        assertThat(events)
                .extracting(OrderEvent::getEventType)
                .containsExactly("OrderAccepted", "OrderFilled", "OrderFilled");
        assertThat(events.get(1).getStatus()).isEqualTo("PARTIALLY_FILLED");
        assertThat(events.get(1).getFillQty()).isEqualByComparingTo("0.0004");
        assertThat(events.get(2).getStatus()).isEqualTo("FILLED");
        assertThat(events.get(2).getFillQty()).isEqualByComparingTo("0.0006");
        assertThat(events.get(2).getFilledQty()).isEqualByComparingTo("0.001");
    }

    @Test
    void aStuckNewOrderIsReleasedAndRejectedLocally() {
        long id = order("dave", OrderStatus.NEW, false);
        LedgerFreezeStub.FROZEN.put(id, new LedgerFreezeStub.Freeze(id, "dave", "USD", new BigDecimal("20.05")));
        long fresh = order("dave", OrderStatus.NEW, false);
        age(id, Duration.ofMinutes(5));

        await().atMost(WAIT).until(() -> status(id).equals("REJECTED_LOCAL"));

        assertThat(jdbc.queryForObject("SELECT reject_reason FROM orders WHERE id = ?", String.class, id))
                .isEqualTo("LEDGER_UNAVAILABLE");
        assertThat(LedgerFreezeStub.FROZEN).doesNotContainKey(id);
        // Placement still running (not stuck yet) is left alone; REJECTED_LOCAL has no event.
        assertThat(status(fresh)).isEqualTo("NEW");
        assertThat(events()).isEmpty();
        assertThat(recoverRecords(id)).singleElement().satisfies(event -> {
            assertThat(event.getActorId()).isEqualTo("system:order-recovery");
            assertThat(event.getReason()).isEqualTo("stuck NEW, rejected with LEDGER_UNAVAILABLE");
            assertThat(event.getAfter()).contains("\"status\":\"REJECTED_LOCAL\"");
        });
        assertThat(recoverRecords(fresh)).isEmpty();
    }
}
