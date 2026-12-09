package com.cryptotrading.order;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;

import com.cryptotrading.api.risk.CheckRequest;
import com.cryptotrading.api.risk.CheckResponse;
import com.cryptotrading.api.risk.RiskServiceGrpc;
import com.cryptotrading.order.model.dto.OrderResponse;
import com.cryptotrading.order.model.dto.PlaceOrderRequest;
import com.cryptotrading.order.model.enums.OrderSide;
import com.cryptotrading.order.model.enums.OrderSource;
import com.cryptotrading.order.model.enums.OrderType;
import com.cryptotrading.order.model.enums.TimeInForce;
import com.cryptotrading.order.service.OrderService;
import com.redis.testcontainers.RedisContainer;
import io.grpc.Server;
import io.grpc.ServerBuilder;
import io.grpc.stub.StreamObserver;
import java.io.IOException;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.web.client.RestClient;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * The first half of the order Saga over HTTP (design.md 5.3.2) against real PostgreSQL and Redis, a fake risk gRPC
 * server and a ledger stub: idempotency, R08, risk and ledger rejections, the freeze amount and the submit queue. A
 * bearer token {@code <sub>} is accepted as a token of user {@code <sub>}.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Testcontainers
@TestPropertySource(
        locations = "classpath:no-nacos.properties",
        properties = {
            "spring.flyway.create-schemas=true",
            // The recovery jobs (P5-T07) would resolve what these tests leave UNKNOWN; OrderRecoveryIntegrationTest.
            "order.recovery.enabled=false",
            // Placement only: orders stay FUNDS_FROZEN (submission is OrderSubmitIntegrationTest), nothing may
            // reach Alpaca or Kafka.
            "order.submit.enabled=false",
            "alpaca.key-id=test-key",
            "alpaca.secret-key=test-secret",
            "alpaca.trading-url=http://localhost:1",
            "alpaca.data-url=http://localhost:1",
            "crypto-trading.outbox.enabled=false",
            "spring.kafka.bootstrap-servers=localhost:1",
            "apicurio.registry.url=http://localhost:1/apis/registry/v3"
        })
class OrderPlacementIntegrationTest {

    static final int CONCURRENT_REQUESTS = 16;
    static final ParameterizedTypeReference<Map<String, Object>> BODY = new ParameterizedTypeReference<>() {};

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(
            DockerImageName.parse("timescale/timescaledb:2.32.1-pg18").asCompatibleSubstituteFor("postgres"));

    @Container
    @ServiceConnection
    static final RedisContainer REDIS = new RedisContainer(DockerImageName.parse("redis:8.8.4-alpine"));

    /** Users risk rejects with R04; every request risk received. */
    static final Set<String> RISK_REJECTS = ConcurrentHashMap.newKeySet();

    static final List<CheckRequest> RISK_CALLS = new CopyOnWriteArrayList<>();
    static final Server RISK = startRisk();

    @DynamicPropertySource
    static void collaborators(DynamicPropertyRegistry registry) {
        LedgerFreezeStub.register(registry);
        registry.add("spring.grpc.client.channel.risk.target", () -> "static://127.0.0.1:" + RISK.getPort());
    }

    @AfterAll
    static void stopRisk() {
        RISK.shutdownNow();
    }

    static Server startRisk() {
        try {
            return ServerBuilder.forPort(0)
                    .addService(new RiskServiceGrpc.RiskServiceImplBase() {
                        @Override
                        public void check(CheckRequest request, StreamObserver<CheckResponse> response) {
                            RISK_CALLS.add(request);
                            CheckResponse.Builder answer = CheckResponse.newBuilder();
                            if (RISK_REJECTS.contains(request.getUserId())) {
                                answer.setPassed(false).setRule("R04").setMessage("too far from the market");
                            } else {
                                answer.setPassed(true);
                            }
                            response.onNext(answer.build());
                            response.onCompleted();
                        }
                    })
                    .build()
                    .start();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @LocalServerPort
    int port;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    StringRedisTemplate redis;

    @MockitoBean
    JwtDecoder jwtDecoder;

    @Autowired
    OrderService orderService;

    RestClient client;

    @BeforeEach
    void setUp() {
        jdbc.execute("TRUNCATE submit_outbox, order_idempotency, order_fill, orders, audit_outbox CASCADE");
        redis.getConnectionFactory().getConnection().serverCommands().flushAll();
        LedgerFreezeStub.reset();
        RISK_REJECTS.clear();
        RISK_CALLS.clear();
        client = RestClient.builder()
                .baseUrl("http://localhost:" + port)
                .defaultStatusHandler(HttpStatusCode::isError, (request, response) -> {})
                .build();
        given(jwtDecoder.decode(anyString())).willAnswer(call -> {
            String subject = call.getArgument(0);
            // A service client (svc-*) has the internal scope and no roles (P4-T04).
            return Jwt.withTokenValue(subject)
                    .header("alg", "none")
                    .subject(subject)
                    .claim("scope", subject.startsWith("svc-") ? "internal.order" : "")
                    .claim("azp", subject)
                    .claim("preferred_username", subject)
                    .issuedAt(Instant.now())
                    .expiresAt(Instant.now().plusSeconds(300))
                    .build();
        });
    }

    ResponseEntity<Map<String, Object>> place(String userId, UUID key, String body) {
        return client.post()
                .uri("/api/orders")
                .header("Authorization", "Bearer " + userId)
                .header("Idempotency-Key", key.toString())
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .retrieve()
                .toEntity(BODY);
    }

    static String limit(String side, String qty, String price) {
        return """
                {"symbol":"BTC/USD","side":"%s","type":"LIMIT","tif":"GTC","qty":"%s","limitPrice":"%s"}
                """.formatted(side, qty, price);
    }

    static long orderId(ResponseEntity<Map<String, Object>> response) {
        return ((Number) Objects.requireNonNull(response.getBody()).get("orderId")).longValue();
    }

    static Object field(ResponseEntity<Map<String, Object>> response, String name) {
        return Objects.requireNonNull(response.getBody()).get(name);
    }

    String status(long orderId) {
        return jdbc.queryForObject("SELECT status FROM orders WHERE id = ?", String.class, orderId);
    }

    int queued(long orderId) {
        Integer count = jdbc.queryForObject(
                "SELECT count(*) FROM submit_outbox WHERE order_id = ? AND status = 'PENDING'", Integer.class, orderId);
        return count == null ? 0 : count;
    }

    @Test
    void aLimitBuyIsFrozenWithFeeAndQueuedForSubmission() {
        UUID key = UUID.randomUUID();
        ResponseEntity<Map<String, Object>> response = place("alice", key, limit("BUY", "0.001", "60000"));

        assertThat(response.getStatusCode().value()).isEqualTo(202);
        long id = orderId(response);
        assertThat(field(response, "status")).isEqualTo("FUNDS_FROZEN");
        // P7-T06: the key is kept on the order, for order.events.
        assertThat(jdbc.queryForObject("SELECT idempotency_key FROM orders WHERE id = ?", UUID.class, id))
                .isEqualTo(key);
        assertThat(field(response, "clientOrderId")).isEqualTo("ct-" + id);
        assertThat(status(id)).isEqualTo("FUNDS_FROZEN");
        assertThat(queued(id)).isEqualTo(1);
        LedgerFreezeStub.Freeze freeze = LedgerFreezeStub.FROZEN.get(id);
        assertThat(freeze.userId()).isEqualTo("alice");
        assertThat(freeze.asset()).isEqualTo("USD");
        // 0.001 x 60000 x (1 + 0.0025)
        assertThat(freeze.amount()).isEqualByComparingTo("60.15");
        assertThat(RISK_CALLS).singleElement().satisfies(request -> {
            assertThat(request.getUserId()).isEqualTo("alice");
            assertThat(request.getLimitPrice()).isEqualTo("60000");
        });
        // P6-T04: ORDER_CREATE by the user, NEW before and FUNDS_FROZEN after.
        assertThat(AuditRecords.of(jdbc, "ORDER", Long.toString(id)))
                .singleElement()
                .satisfies(event -> {
                    assertThat(event.getAction()).isEqualTo("ORDER_CREATE");
                    assertThat(event.getResult()).isEqualTo("SUCCESS");
                    assertThat(event.getActorType()).isEqualTo("USER");
                    assertThat(event.getActorId()).isEqualTo("alice");
                    assertThat(event.getOnBehalfOf()).isNull();
                    assertThat(event.getBefore()).contains("\"status\":\"NEW\"", "\"source\":\"MANUAL\"");
                    assertThat(event.getAfter()).contains("\"status\":\"FUNDS_FROZEN\"", "\"limitPrice\":\"60000");
                });
    }

    @Test
    void aSellFreezesTheBaseAsset() {
        long id = orderId(place("alice", UUID.randomUUID(), limit("SELL", "0.002", "70000")));

        assertThat(status(id)).isEqualTo("FUNDS_FROZEN");
        LedgerFreezeStub.Freeze freeze = LedgerFreezeStub.FROZEN.get(id);
        assertThat(freeze.asset()).isEqualTo("BTC");
        assertThat(freeze.amount()).isEqualByComparingTo("0.002");
    }

    @Test
    void aRepeatedKeyReturnsTheSameOrderWithoutAnotherFreeze() {
        UUID key = UUID.randomUUID();
        long first = orderId(place("alice", key, limit("BUY", "0.001", "60000")));
        ResponseEntity<Map<String, Object>> again = place("alice", key, limit("BUY", "0.001", "60000"));

        assertThat(again.getStatusCode().value()).isEqualTo(202);
        assertThat(orderId(again)).isEqualTo(first);
        assertThat(field(again, "status")).isEqualTo("FUNDS_FROZEN");
        assertThat(LedgerFreezeStub.callsFor(first)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM orders", Integer.class))
                .isEqualTo(1);
    }

    @Test
    void theSameKeyOfAnotherUserIsAnotherOrder() {
        UUID key = UUID.randomUUID();
        long alice = orderId(place("alice", key, limit("BUY", "0.001", "60000")));
        long bob = orderId(place("bob", key, limit("BUY", "0.001", "60000")));

        assertThat(bob).isNotEqualTo(alice);
    }

    @Test
    void concurrentRequestsWithOneKeyCreateOneOrderAndOneFreeze() throws Exception {
        UUID key = UUID.randomUUID();
        CountDownLatch start = new CountDownLatch(1);
        List<Future<ResponseEntity<Map<String, Object>>>> futures = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(CONCURRENT_REQUESTS)) {
            for (int i = 0; i < CONCURRENT_REQUESTS; i++) {
                futures.add(pool.submit(() -> {
                    start.await();
                    return place("alice", key, limit("BUY", "0.001", "60000"));
                }));
            }
            start.countDown();
        }

        Set<Long> ids = ConcurrentHashMap.newKeySet();
        for (Future<ResponseEntity<Map<String, Object>>> future : futures) {
            ResponseEntity<Map<String, Object>> response = future.get();
            assertThat(response.getStatusCode().value()).isEqualTo(202);
            ids.add(orderId(response));
        }
        assertThat(ids).hasSize(1);
        long id = ids.iterator().next();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM orders", Integer.class))
                .isEqualTo(1);
        assertThat(LedgerFreezeStub.CALLS).hasSize(1);
        assertThat(RISK_CALLS).hasSize(1);
        assertThat(status(id)).isEqualTo("FUNDS_FROZEN");
        assertThat(queued(id)).isEqualTo(1);
    }

    /**
     * Key scenario 5, order side (design.md 13, P5-T10): 50 different orders of one user at the same time, with a
     * ledger that keeps a real balance (1,000 USD, 40.1 USD per order). Every order ends in a definite state: frozen
     * and queued, or REJECTED_LOCAL INSUFFICIENT_BALANCE without a freeze; nothing is left NEW. ledger's own
     * concurrency is ledger's ConcurrentFreezeScenarioTest.
     */
    @Test
    void fiftyConcurrentOrdersOfOneUserAreFrozenOrRejectedConsistently() throws Exception {
        int orders = 50;
        LedgerFreezeStub.BALANCES.put("erin", new BigDecimal("1000"));
        CountDownLatch start = new CountDownLatch(1);
        List<Future<ResponseEntity<Map<String, Object>>>> futures = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(orders)) {
            for (int i = 0; i < orders; i++) {
                futures.add(pool.submit(() -> {
                    start.await();
                    // 0.001 x 40000 x 1.0025 = 40.1 USD each: 24 fit into 1,000.
                    return place("erin", UUID.randomUUID(), limit("BUY", "0.001", "40000"));
                }));
            }
            start.countDown();
        }

        List<Long> frozen = new ArrayList<>();
        List<Long> rejected = new ArrayList<>();
        for (Future<ResponseEntity<Map<String, Object>>> future : futures) {
            ResponseEntity<Map<String, Object>> response = future.get();
            assertThat(response.getStatusCode().value()).isEqualTo(202);
            long id = orderId(response);
            if ("FUNDS_FROZEN".equals(field(response, "status"))) {
                frozen.add(id);
            } else {
                assertThat(field(response, "status")).isEqualTo("REJECTED_LOCAL");
                assertThat(field(response, "rejectReason")).isEqualTo("INSUFFICIENT_BALANCE");
                rejected.add(id);
            }
        }
        assertThat(frozen).hasSize(24);
        assertThat(rejected).hasSize(26);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM orders WHERE user_id = 'erin'", Integer.class))
                .isEqualTo(orders);
        assertThat(jdbc.queryForObject(
                        "SELECT count(*) FROM orders WHERE user_id = 'erin'"
                                + " AND status NOT IN ('FUNDS_FROZEN', 'REJECTED_LOCAL')",
                        Integer.class))
                .isZero();
        assertThat(frozen).allSatisfy(id -> {
            assertThat(status(id)).isEqualTo("FUNDS_FROZEN");
            assertThat(queued(id)).isEqualTo(1);
            assertThat(LedgerFreezeStub.FROZEN).containsKey(id);
        });
        assertThat(rejected).allSatisfy(id -> {
            assertThat(status(id)).isEqualTo("REJECTED_LOCAL");
            assertThat(queued(id)).isZero();
            assertThat(LedgerFreezeStub.FROZEN).doesNotContainKey(id);
        });
        assertThat(LedgerFreezeStub.BALANCES.get("erin")).isEqualByComparingTo("37.6");
    }

    @Test
    void aRiskRejectionIsRejectedLocallyWithoutFreezing() {
        RISK_REJECTS.add("carol");

        ResponseEntity<Map<String, Object>> response = place("carol", UUID.randomUUID(), limit("BUY", "0.001", "1"));

        assertThat(response.getStatusCode().value()).isEqualTo(202);
        assertThat(field(response, "status")).isEqualTo("REJECTED_LOCAL");
        assertThat(field(response, "rejectReason")).isEqualTo("R04");
        assertThat(status(orderId(response))).isEqualTo("REJECTED_LOCAL");
        assertThat(LedgerFreezeStub.CALLS).isEmpty();
        assertThat(queued(orderId(response))).isZero();
        // P6-T04: a local rejection is a failed ORDER_CREATE with the rule as error code; the order is kept.
        assertThat(AuditRecords.of(jdbc, "ORDER", Long.toString(orderId(response))))
                .singleElement()
                .satisfies(event -> {
                    assertThat(event.getAction()).isEqualTo("ORDER_CREATE");
                    assertThat(event.getResult()).isEqualTo("FAILURE");
                    assertThat(event.getErrorCode()).isEqualTo("R04");
                    assertThat(event.getAfter()).contains("\"status\":\"REJECTED_LOCAL\"");
                });
    }

    @Test
    void ordersOfAResettingAccountAreRejectedExceptTheResetsOwn() {
        // P6-T06: account marks the reset in Redis; order checks it before anything else.
        redis.opsForValue().set("account:status:alice", "RESETTING");

        ResponseEntity<Map<String, Object>> blocked = place("alice", UUID.randomUUID(), limit("BUY", "0.001", "60000"));
        OrderResponse resetSell = orderService.place(
                "alice",
                UUID.randomUUID(),
                new PlaceOrderRequest(
                        "BTC/USD",
                        OrderSide.SELL,
                        OrderType.LIMIT,
                        TimeInForce.GTC,
                        new BigDecimal("0.002"),
                        null,
                        new BigDecimal("70000")),
                OrderSource.RESET);

        assertThat(field(blocked, "status")).isEqualTo("REJECTED_LOCAL");
        assertThat(field(blocked, "rejectReason")).isEqualTo("ACCOUNT_RESETTING");
        assertThat(queued(orderId(blocked))).isZero();
        assertThat(AuditRecords.of(jdbc, "ORDER", Long.toString(orderId(blocked))))
                .extracting(e -> e.getAction() + ":" + e.getResult() + ":" + e.getErrorCode())
                .containsExactly("ORDER_CREATE:FAILURE:ACCOUNT_RESETTING");
        assertThat(resetSell.status().name()).isEqualTo("FUNDS_FROZEN");
        assertThat(queued(resetSell.orderId())).isEqualTo(1);
        assertThat(LedgerFreezeStub.CALLS).hasSize(1);

        // The reset ended: the user trades again.
        redis.delete("account:status:alice");
        ResponseEntity<Map<String, Object>> after = place("alice", UUID.randomUUID(), limit("BUY", "0.001", "60000"));

        assertThat(field(after, "status")).isEqualTo("FUNDS_FROZEN");
    }

    @Test
    void aResetSellComesThroughTheInternalApiAndIsPolledWithItsKey() {
        String body = """
                {"userId":"alice","idempotencyKey":"%s","source":"RESET","symbol":"BTC/USD","side":"SELL",\
                "type":"MARKET","tif":"IOC","qty":"0.002"}
                """.formatted(UUID.randomUUID());
        // P6-T06: a reset's own order passes the reset guard.
        redis.opsForValue().set("account:status:alice", "RESETTING");

        ResponseEntity<Map<String, Object>> placed = internal("svc-account", body);
        ResponseEntity<Map<String, Object>> polled = internal("svc-account", body);

        assertThat(placed.getStatusCode().value()).isEqualTo(202);
        assertThat(field(placed, "status")).isEqualTo("FUNDS_FROZEN");
        assertThat(field(placed, "finished")).isEqualTo(false);
        assertThat(field(polled, "orderId")).isEqualTo(field(placed, "orderId"));
        assertThat(LedgerFreezeStub.CALLS).hasSize(1);
        long id = ((Number) field(placed, "orderId")).longValue();
        assertThat(jdbc.queryForObject("SELECT source FROM orders WHERE id = ?", String.class, id))
                .isEqualTo("RESET");
        assertThat(AuditRecords.of(jdbc, "ORDER", Long.toString(id)))
                .singleElement()
                .satisfies(event -> {
                    assertThat(event.getAction()).isEqualTo("ORDER_CREATE");
                    assertThat(event.getActorId()).isEqualTo("system:account-reset");
                    assertThat(event.getOnBehalfOf()).isEqualTo("alice");
                });
        // Only service clients with scope internal.order; and only RESET and STRATEGY orders.
        assertThat(internal("alice", body).getStatusCode().value()).isEqualTo(403);
        assertThat(internal("svc-account", body.replace("RESET", "MANUAL"))
                        .getStatusCode()
                        .value())
                .isEqualTo(400);
    }

    /** P7-T09: a strategy's order, keyed by its signal id, audited as system:strategy on behalf of the owner. */
    @Test
    void aStrategyOrderIsPlacedOnceForItsSignalAndHeldDuringAReset() {
        UUID signal = UUID.randomUUID();
        String body = """
                {"userId":"alice","idempotencyKey":"%s","source":"STRATEGY","symbol":"BTC/USD","side":"BUY",\
                "type":"MARKET","tif":"IOC","notional":"25"}
                """.formatted(signal);

        ResponseEntity<Map<String, Object>> placed = internal("svc-strategy", body);
        ResponseEntity<Map<String, Object>> again = internal("svc-strategy", body);

        assertThat(placed.getStatusCode().value()).isEqualTo(202);
        assertThat(field(placed, "status")).isEqualTo("FUNDS_FROZEN");
        assertThat(field(again, "orderId")).isEqualTo(field(placed, "orderId"));
        assertThat(LedgerFreezeStub.CALLS).hasSize(1);
        long id = ((Number) field(placed, "orderId")).longValue();
        assertThat(jdbc.queryForMap("SELECT source, idempotency_key FROM orders WHERE id = ?", id))
                .containsEntry("source", "STRATEGY")
                .containsEntry("idempotency_key", signal);
        assertThat(AuditRecords.of(jdbc, "ORDER", Long.toString(id)))
                .singleElement()
                .satisfies(event -> {
                    assertThat(event.getAction()).isEqualTo("ORDER_CREATE");
                    assertThat(event.getActorId()).isEqualTo("system:strategy");
                    assertThat(event.getOnBehalfOf()).isEqualTo("alice");
                });

        // Unlike a reset's own orders, strategy orders wait for the reset like the user's.
        redis.opsForValue().set("account:status:alice", "RESETTING");
        ResponseEntity<Map<String, Object>> during = internal(
                "svc-strategy",
                body.replace(signal.toString(), UUID.randomUUID().toString()));
        assertThat(field(during, "status")).isEqualTo("REJECTED_LOCAL");
        assertThat(field(during, "rejectReason")).isEqualTo("ACCOUNT_RESETTING");
    }

    ResponseEntity<Map<String, Object>> internal(String token, String body) {
        return client.post()
                .uri("/internal/orders")
                .header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .retrieve()
                .toEntity(BODY);
    }

    @Test
    void anInsufficientBalanceIsRejectedWithLedgersCode() {
        LedgerFreezeStub.INSUFFICIENT.add("dave");

        ResponseEntity<Map<String, Object>> response = place("dave", UUID.randomUUID(), limit("BUY", "1", "60000"));

        assertThat(field(response, "status")).isEqualTo("REJECTED_LOCAL");
        assertThat(field(response, "rejectReason")).isEqualTo("INSUFFICIENT_BALANCE");
        assertThat(queued(orderId(response))).isZero();
        assertThat(AuditRecords.of(jdbc, "ORDER", Long.toString(orderId(response))))
                .extracting(e -> e.getAction() + ":" + e.getResult() + ":" + e.getErrorCode())
                .containsExactly("ORDER_CREATE:FAILURE:INSUFFICIENT_BALANCE");
    }

    @Test
    void r08RejectsALimitOrderCrossingAnOpenOppositeOrderOfAnyUser() {
        long sell = orderId(place("alice", UUID.randomUUID(), limit("SELL", "0.001", "70000")));
        assertThat(status(sell)).isEqualTo("FUNDS_FROZEN");

        ResponseEntity<Map<String, Object>> crossing = place("bob", UUID.randomUUID(), limit("BUY", "0.001", "70000"));
        ResponseEntity<Map<String, Object>> below = place("bob", UUID.randomUUID(), limit("BUY", "0.001", "69999.99"));

        assertThat(field(crossing, "status")).isEqualTo("REJECTED_LOCAL");
        assertThat(field(crossing, "rejectReason")).isEqualTo("R08");
        assertThat(field(below, "status")).isEqualTo("FUNDS_FROZEN");
        // R08 is decided before risk is asked.
        assertThat(RISK_CALLS).hasSize(2);
    }

    @Test
    void aMarketBuyByQuantityIsFrozenAtTheBestAsk() {
        redis.opsForZSet().add("md:book:BTC/USD:asks", "65000.5:0.3", 65000.5);
        redis.opsForZSet().add("md:book:BTC/USD:asks", "65100:1", 65100);
        redis.opsForHash().put("md:last:BTC/USD", "price", "64000");

        long id = orderId(place("alice", UUID.randomUUID(), """
                {"symbol":"BTC/USD","side":"BUY","type":"MARKET","tif":"IOC","qty":"0.01"}
                """));

        assertThat(status(id)).isEqualTo("FUNDS_FROZEN");
        // 0.01 x 65000.5 x (1 + 0.01 slippage) x (1 + 0.0025 fee), rounded up
        BigDecimal expected =
                new BigDecimal("650.005").multiply(new BigDecimal("1.01")).multiply(new BigDecimal("1.0025"));
        assertThat(LedgerFreezeStub.FROZEN.get(id).amount()).isEqualByComparingTo(expected);
    }

    @Test
    void aMarketBuyByQuantityWithoutAnyPriceIsRejected() {
        ResponseEntity<Map<String, Object>> response = place("alice", UUID.randomUUID(), """
                {"symbol":"BTC/USD","side":"BUY","type":"MARKET","tif":"IOC","qty":"0.01"}
                """);

        assertThat(field(response, "status")).isEqualTo("REJECTED_LOCAL");
        assertThat(field(response, "rejectReason")).isEqualTo("NO_REFERENCE_PRICE");
        assertThat(LedgerFreezeStub.CALLS).isEmpty();
    }

    @Test
    void anInvalidCombinationIsBadRequestWithoutAnOrder() {
        ResponseEntity<Map<String, Object>> response = place("alice", UUID.randomUUID(), """
                {"symbol":"BTC/USD","side":"SELL","type":"MARKET","tif":"IOC","notional":"100"}
                """);

        assertThat(response.getStatusCode().value()).isEqualTo(400);
        assertThat(field(response, "code")).isEqualTo("INVALID_ORDER");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM orders", Integer.class))
                .isZero();
    }
}
