package com.cryptotrading.order;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import com.cryptotrading.alpaca.client.AlpacaTradingApi;
import com.cryptotrading.alpaca.stream.StreamState;
import com.cryptotrading.alpaca.stream.TradeUpdatesStream;
import com.cryptotrading.api.order.CancelAllResponse;
import com.cryptotrading.api.order.SystemOrderResponse;
import com.cryptotrading.common.core.error.BusinessException;
import com.cryptotrading.common.leader.LeaderState;
import com.cryptotrading.common.web.paging.PageResponse;
import com.cryptotrading.events.audit.AuditEvent;
import com.cryptotrading.events.order.OrderEvent;
import com.cryptotrading.order.controller.InternalOrderController;
import com.cryptotrading.order.exception.OrderErrorCode;
import com.cryptotrading.order.mapper.OrderMapper;
import com.cryptotrading.order.model.dto.OrderDetailResponse;
import com.cryptotrading.order.model.dto.OrderResponse;
import com.cryptotrading.order.model.entity.Order;
import com.cryptotrading.order.model.enums.OrderSide;
import com.cryptotrading.order.model.enums.OrderSource;
import com.cryptotrading.order.model.enums.OrderType;
import com.cryptotrading.order.model.enums.TimeInForce;
import com.cryptotrading.order.service.CancelService;
import com.cryptotrading.order.service.OrderQueryService;
import com.cryptotrading.order.statemachine.OrderStatus;
import com.redis.testcontainers.RedisContainer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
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
 * Cancelation and the order queries (design.md 5.3.6, 7.1; P5-T08) in the running service: the leader holds the
 * trade updates stream of alpaca-mock (own process), and the open orders poll runs with short intervals. The HTTP
 * mapping is covered by OrderControllerTest; here the services are called with the user id the controller passes.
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
            "order.submit.poll-interval=50ms",
            "order.recovery.unknown-interval=300ms",
            "order.recovery.poll-interval=300ms",
            "order.recovery.poll-quiet=1s"
        })
class OrderCancelIntegrationTest {

    static final Duration WAIT = Duration.ofSeconds(30);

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
    CancelService cancels;

    @Autowired
    OrderQueryService queries;

    @Autowired
    InternalOrderController internal;

    @MockitoBean
    JwtDecoder jwtDecoder;

    @BeforeEach
    void setUp() {
        AlpacaMockProcess.reset();
        jdbc.execute("TRUNCATE submit_outbox, order_idempotency, order_fill, outbox, audit_outbox, orders CASCADE");
        jdbc.update("UPDATE shedlock SET lock_until = locked_at");
        redis.getConnectionFactory().getConnection().serverCommands().flushAll();
        await().atMost(WAIT).until(() -> leader.isLeader() && stream.state() == StreamState.CONNECTED);
    }

    /** A limit buy of 0.001 BTC at 20000 queued for Alpaca (it rests there until the book crosses it). */
    long order(String userId, String symbol, OrderStatus status) {
        long id = orders.nextId();
        Order order = new Order();
        order.setId(id);
        order.setClientOrderId(Order.clientOrderId(id));
        order.setUserId(userId);
        order.setSymbol(symbol);
        order.setSource(OrderSource.MANUAL);
        order.setType(OrderType.LIMIT);
        order.setSide(OrderSide.BUY);
        order.setTif(TimeInForce.GTC);
        order.setQty(new BigDecimal("0.001"));
        order.setLimitPrice(new BigDecimal("20000"));
        order.setStatus(status);
        order.setFilledQty(BigDecimal.ZERO);
        orders.insert(order);
        if (status == OrderStatus.FUNDS_FROZEN) {
            jdbc.update("INSERT INTO submit_outbox (order_id) VALUES (?)", id);
        }
        return id;
    }

    long accepted(String userId) {
        long id = order(userId, "BTC/USD", OrderStatus.FUNDS_FROZEN);
        await().atMost(WAIT).until(() -> status(id).equals("ACCEPTED"));
        return id;
    }

    String status(long id) {
        return jdbc.queryForObject("SELECT status FROM orders WHERE id = ?", String.class, id);
    }

    List<String> eventTypes(long id) {
        return events(id).stream().map(OrderEvent::getEventType).toList();
    }

    List<OrderEvent> events(long id) {
        return jdbc
                .query("SELECT payload FROM outbox WHERE topic = 'order.events' ORDER BY id", (rs, row) -> {
                    try {
                        return OrderEvent.getDecoder().decode(rs.getBytes("payload"));
                    } catch (IOException e) {
                        throw new UncheckedIOException(e);
                    }
                })
                .stream()
                .filter(e -> e.getOrderId() == id)
                .toList();
    }

    static void crossTheBook(String size) {
        AlpacaMockProcess.post("/admin/orderbooks", """
                {"symbol":"BTC/USD","bids":[{"p":19000,"s":1}],"asks":[{"p":19500,"s":%s}]}
                """.formatted(size));
    }

    static OrderErrorCode code(Throwable e) {
        return (OrderErrorCode) ((BusinessException) e).getErrorCode();
    }

    @Test
    void aRestingOrderIsCanceledAtAlpacaAndAnnounced() {
        long id = accepted("alice");

        OrderResponse response = cancels.cancel("alice", id);

        assertThat(response.status()).isEqualTo(OrderStatus.CANCEL_REQUESTED);
        await().atMost(WAIT).until(() -> status(id).equals("CANCELED"));
        assertThat(alpaca.getOrderByClientOrderId("ct-" + id).status())
                .isEqualTo(com.cryptotrading.alpaca.model.trading.OrderStatus.CANCELED);
        // OrderCanceled is what makes ledger release the freeze (P5-T05).
        assertThat(eventTypes(id)).containsExactly("OrderAccepted", "OrderCanceled");
        // Canceling again: final now.
        assertThatThrownBy(() -> cancels.cancel("alice", id))
                .satisfies(e -> assertThat(code(e)).isEqualTo(OrderErrorCode.ORDER_NOT_CANCELABLE));
        // P6-T04: both attempts audited; the refused one with the error code.
        List<AuditEvent> audit = cancelRecords(id);
        assertThat(audit)
                .extracting(e -> e.getResult() + ":" + e.getErrorCode())
                .containsExactly("SUCCESS:null", "FAILURE:ORDER_NOT_CANCELABLE");
        assertThat(audit.get(0).getBefore()).contains("\"status\":\"ACCEPTED\"");
        assertThat(audit.get(0).getAfter()).contains("\"status\":\"CANCEL_REQUESTED\"");
    }

    private List<AuditEvent> cancelRecords(long id) {
        return AuditRecords.of(jdbc, "ORDER", Long.toString(id)).stream()
                .filter(e -> e.getAction().equals("ORDER_CANCEL"))
                .toList();
    }

    @Test
    void cancelAllOfAResetCancelsEveryOpenOrderOfTheUser() {
        long first = accepted("alice");
        long second = accepted("alice");
        long bobs = accepted("bob");

        CancelAllResponse response = internal.cancelAll("alice");

        assertThat(response.cancelRequested()).isEqualTo(2);
        await().atMost(WAIT).until(() -> internal.cancelAll("alice").openOrders() == 0);
        assertThat(status(first)).isEqualTo("CANCELED");
        assertThat(status(second)).isEqualTo("CANCELED");
        assertThat(status(bobs)).isEqualTo("ACCEPTED");
        // P6-T07: recorded as the reset, on behalf of the user; the repeats requested nothing more.
        assertThat(cancelRecords(first)).singleElement().satisfies(event -> {
            assertThat(event.getActorType()).isEqualTo("SYSTEM");
            assertThat(event.getActorId()).isEqualTo("system:account-reset");
            assertThat(event.getOnBehalfOf()).isEqualTo("alice");
        });
    }

    /** P7-T08: a paused grid's orders, one by one; the answer is the order as it is, never a refusal. */
    @Test
    void aStrategyCancelOfOneOrderAnswersItsStatus() {
        long open = accepted("alice");
        long notAtAlpacaYet = order("alice", "BTC/USD", OrderStatus.UNKNOWN);
        long bobs = accepted("bob");

        assertThat(internal.cancel("alice", open).status()).isEqualTo("CANCEL_REQUESTED");
        await().atMost(WAIT).until(() -> status(open).equals("CANCELED"));
        SystemOrderResponse again = internal.cancel("alice", open);
        assertThat(again.status()).isEqualTo("CANCELED");
        assertThat(again.finished()).isTrue();
        assertThat(internal.cancel("alice", notAtAlpacaYet).status()).isEqualTo("UNKNOWN");
        assertThatThrownBy(() -> internal.cancel("alice", bobs))
                .satisfies(e -> assertThat(code(e)).isEqualTo(OrderErrorCode.ORDER_NOT_FOUND));

        assertThat(status(bobs)).isEqualTo("ACCEPTED");
        assertThat(status(notAtAlpacaYet)).isEqualTo("UNKNOWN");
        // Recorded as the strategy on behalf of the user; the answers without a cancel record nothing.
        assertThat(cancelRecords(open)).singleElement().satisfies(event -> {
            assertThat(event.getActorId()).isEqualTo("system:strategy");
            assertThat(event.getOnBehalfOf()).isEqualTo("alice");
        });
        assertThat(cancelRecords(notAtAlpacaYet)).isEmpty();
    }

    @Test
    void usersOnlySeeAndCancelTheirOwnOrders() {
        long id = accepted("alice");

        assertThatThrownBy(() -> cancels.cancel("bob", id))
                .satisfies(e -> assertThat(code(e)).isEqualTo(OrderErrorCode.ORDER_NOT_FOUND));
        assertThatThrownBy(() -> queries.get("bob", id))
                .satisfies(e -> assertThat(code(e)).isEqualTo(OrderErrorCode.ORDER_NOT_FOUND));
        assertThat(queries.list("bob", List.of(), null, 1, 20).total()).isZero();

        assertThat(status(id)).isEqualTo("ACCEPTED");
        assertThat(alpaca.getOrderByClientOrderId("ct-" + id).status())
                .isEqualTo(com.cryptotrading.alpaca.model.trading.OrderStatus.NEW);
        assertThat(queries.list("alice", List.of(), null, 1, 20).items())
                .extracting(OrderResponse::orderId)
                .containsExactly(id);
        // The attempt on someone else's order is audited as a failure.
        assertThat(cancelRecords(id))
                .extracting(e -> e.getResult() + ":" + e.getErrorCode())
                .containsExactly("FAILURE:ORDER_NOT_FOUND");
    }

    @Test
    void anOrderNotAtAlpacaYetIsNotCancelable() {
        long id = order("alice", "BTC/USD", OrderStatus.UNKNOWN);

        assertThatThrownBy(() -> cancels.cancel("alice", id))
                .satisfies(e -> assertThat(code(e)).isEqualTo(OrderErrorCode.ORDER_NOT_CANCELABLE));
        assertThat(status(id)).isEqualTo("UNKNOWN");
    }

    @Test
    void whenTheFillsWinTheRaceTheOrderEndsFilled() {
        // The fill happens at Alpaca and its report is lost; then the user cancels. Alpaca refuses (422, filled),
        // the order waits in CANCEL_REQUESTED and the open orders poll brings the fill: FILLED, not CANCELED.
        long id = accepted("alice");
        AlpacaMockProcess.post("/admin/faults", "{\"drop_rate\":1.0}");
        crossTheBook("1");
        await().atMost(WAIT)
                .until(() -> alpaca.getOrderByClientOrderId("ct-" + id).status()
                        == com.cryptotrading.alpaca.model.trading.OrderStatus.FILLED);

        assertThat(cancels.cancel("alice", id).status()).isEqualTo(OrderStatus.CANCEL_REQUESTED);

        await().atMost(WAIT).until(() -> status(id).equals("FILLED"));
        assertThat(eventTypes(id)).containsExactly("OrderAccepted", "OrderFilled");
        OrderDetailResponse detail = queries.get("alice", id);
        assertThat(detail.order().filledQty()).isEqualByComparingTo("0.001");
        assertThat(detail.fills()).singleElement().satisfies(fill -> {
            assertThat(fill.qty()).isEqualByComparingTo("0.001");
            assertThat(fill.price()).isEqualByComparingTo("20000");
            assertThat(fill.recovered()).isTrue();
        });
    }

    @Test
    void aFillReportedAfterTheCancelRequestWins() {
        // Cancel requested here while Alpaca fills first: the fill report moves CANCEL_REQUESTED to FILLED.
        long id = accepted("alice");
        AlpacaMockProcess.post("/admin/faults", "{\"delay_ms\":1500}");
        Thread cancel = Thread.ofVirtual().start(() -> cancels.cancel("alice", id));
        await().atMost(WAIT).until(() -> status(id).equals("CANCEL_REQUESTED"));
        AlpacaMockProcess.post("/admin/faults", "{}");
        crossTheBook("1");

        await().atMost(WAIT).until(() -> status(id).equals("FILLED"));
        assertThat(eventTypes(id)).containsExactly("OrderAccepted", "OrderFilled");
        assertThat(queries.get("alice", id).fills())
                .singleElement()
                .satisfies(fill -> assertThat(fill.recovered()).isFalse());
        await().atMost(WAIT).until(() -> !cancel.isAlive());
    }

    @Test
    void aCancelAlpacaDidNotGetIsSentAgainByThePoll() {
        long id = accepted("alice");
        AlpacaMockProcess.post("/admin/faults", "{\"rate429\":1.0}");

        // Every REST call answers 429: the cancel is not sent, the order waits in CANCEL_REQUESTED.
        assertThat(cancels.cancel("alice", id).status()).isEqualTo(OrderStatus.CANCEL_REQUESTED);

        AlpacaMockProcess.post("/admin/faults", "{}");
        assertThat(alpaca.getOrderByClientOrderId("ct-" + id).status())
                .isIn(
                        com.cryptotrading.alpaca.model.trading.OrderStatus.NEW,
                        com.cryptotrading.alpaca.model.trading.OrderStatus.CANCELED);
        await().atMost(Duration.ofSeconds(60)).until(() -> status(id).equals("CANCELED"));
        assertThat(eventTypes(id)).containsExactly("OrderAccepted", "OrderCanceled");
    }

    @Test
    void theListFiltersByStatusAndSymbolNewestFirst() {
        long a = order("carol", "BTC/USD", OrderStatus.FILLED);
        long b = order("carol", "ETH/USD", OrderStatus.ACCEPTED);
        long c = order("carol", "BTC/USD", OrderStatus.PARTIALLY_FILLED);
        long d = order("carol", "BTC/USD", OrderStatus.CANCELED);
        order("dave", "BTC/USD", OrderStatus.ACCEPTED);

        PageResponse<OrderResponse> open =
                queries.list("carol", List.of(OrderStatus.ACCEPTED, OrderStatus.PARTIALLY_FILLED), null, 1, 20);
        PageResponse<OrderResponse> btc = queries.list("carol", List.of(), "btc/usd", 1, 2);
        PageResponse<OrderResponse> btcPage2 = queries.list("carol", List.of(), "BTC/USD", 2, 2);

        assertThat(open.items()).extracting(OrderResponse::orderId).containsExactly(c, b);
        assertThat(btc.items()).extracting(OrderResponse::orderId).containsExactly(d, c);
        assertThat(btc.total()).isEqualTo(3);
        assertThat(btcPage2.items()).extracting(OrderResponse::orderId).containsExactly(a);
    }
}
