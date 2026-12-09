package com.cryptotrading.risk;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.cryptotrading.api.risk.CheckRequest;
import com.cryptotrading.api.risk.CheckResponse;
import com.cryptotrading.api.risk.OrderSource;
import com.cryptotrading.api.risk.OrderType;
import com.cryptotrading.api.risk.RiskServiceGrpc;
import com.cryptotrading.api.risk.Side;
import com.cryptotrading.api.risk.TimeInForce;
import com.cryptotrading.risk.client.AuditEventPublisher;
import com.redis.testcontainers.RedisContainer;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.grpc.ManagedChannel;
import io.grpc.ManagedChannelBuilder;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.grpc.test.autoconfigure.LocalGrpcServerPort;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

/**
 * R06 / R07 switched on (P7-T02) over a real gRPC connection: the figures come from ledger's Redis cache
 * {@code pf:summary:{userId}}; without it, from ledger's internal summary (a stand-in HTTP server here, which also
 * serves Keycloak's token endpoint). Both rules only limit buys.
 */
@SpringBootTest(
        properties = {
            "spring.grpc.server.port=0",
            "risk.daily-loss-limit.enabled=true",
            "risk.concentration-limit.enabled=true"
        })
@TestPropertySource(locations = "classpath:no-nacos.properties")
@Testcontainers
class PortfolioRulesIntegrationTest {

    @Container
    @ServiceConnection
    static final RedisContainer REDIS = new RedisContainer(DockerImageName.parse("redis:8.8.4-alpine"));

    static final String BTC_RULES = """
            {"symbol":"BTC/USD","status":"ACTIVE","minOrderSize":"0.000022","qtyIncrement":"0.000000001",\
            "priceIncrement":"0.000000001","minOrderNotional":"10","updatedAt":"2026-12-07T00:00:00Z"}""";

    static final HttpServer LEDGER = startLedger();
    /** Paths ledger was asked for. */
    static final List<String> LEDGER_CALLS = new CopyOnWriteArrayList<>();
    /** Summary JSON per user; a missing user gets 500. */
    static final Map<String, String> LEDGER_SUMMARIES = new HashMap<>();

    @DynamicPropertySource
    static void ledger(DynamicPropertyRegistry registry) {
        String base = "http://127.0.0.1:" + LEDGER.getAddress().getPort();
        registry.add("crypto-trading.internal-client.urls.ledger", () -> base);
        registry.add("crypto-trading.internal-client.token-uri", () -> base + "/token");
    }

    @LocalGrpcServerPort
    int port;

    @Autowired
    StringRedisTemplate redis;

    @MockitoBean
    AuditEventPublisher auditPublisher;

    ManagedChannel channel;
    RiskServiceGrpc.RiskServiceBlockingStub risk;
    String today = LocalDate.now(ZoneOffset.UTC).toString();

    @BeforeEach
    void setUp() {
        Set<String> keys = redis.keys("*");
        if (!keys.isEmpty()) {
            redis.delete(keys);
        }
        redis.opsForHash().put("md:assets", "BTC/USD", BTC_RULES);
        redis.opsForHash().put("md:last:BTC/USD", "price", "50000");
        redis.convertAndSend("md:assets:invalidate", "BTC/USD");
        LEDGER_CALLS.clear();
        LEDGER_SUMMARIES.clear();
        channel = ManagedChannelBuilder.forAddress("localhost", port)
                .usePlaintext()
                .build();
        risk = RiskServiceGrpc.newBlockingStub(channel);
    }

    @AfterEach
    void tearDown() throws InterruptedException {
        channel.shutdownNow().awaitTermination(5, TimeUnit.SECONDS);
    }

    @AfterAll
    static void stopLedger() {
        LEDGER.stop(0);
    }

    @Test
    void r06RejectsBuysOnceHalfTheInitialFundsAreLostToday() {
        cache("u-loss", "1000", "1000", "-500", today, Map.of("USD", "1000"));

        assertRejected(check(order("u-loss", Side.BUY)), "R06");
        // Selling stays possible.
        assertThat(check(order("u-loss", Side.SELL)).getPassed()).isTrue();
        assertThat(LEDGER_CALLS).isEmpty();
    }

    @Test
    void r06CountsOnlyTodaysLoss() {
        cache(
                "u-yesterday",
                "1000",
                "1000",
                "-900",
                LocalDate.parse(today).minusDays(1).toString(),
                Map.of());

        assertThat(check(order("u-yesterday", Side.BUY)).getPassed()).isTrue();
    }

    @Test
    void r07RejectsABuyThatMakesOneAssetMoreThan80Percent() {
        // 1000 in total, 750 BTC: + 50 (0.001 × 50,000) = 80% passes, + 100 = 85% does not.
        cache("u-btc", "1000", "1000", "0", today, Map.of("BTC", "750", "USD", "250"));

        assertThat(check(order("u-btc", Side.BUY)).getPassed()).isTrue();
        assertRejected(check(order("u-btc", Side.BUY, "0.002")), "R07");
    }

    @Test
    void withoutTheCacheLedgerIsAsked() {
        LEDGER_SUMMARIES.put("u-miss", summaryJson("u-miss", "1000", "1000", "-600", Map.of()));

        assertRejected(check(order("u-miss", Side.BUY)), "R06");
        assertThat(LEDGER_CALLS).containsExactly("/internal/portfolio/u-miss/summary");
    }

    @Test
    void anIncompleteCacheEntryIsNotUsed() {
        // Written by a ledger before P7-T02: no initialFunds.
        redis.opsForHash().putAll("pf:summary:u-old", Map.of("equity", "1000", "realizedPnlToday", "0", "day", today));
        LEDGER_SUMMARIES.put("u-old", summaryJson("u-old", "1000", "1000", "0", Map.of()));

        assertThat(check(order("u-old", Side.BUY)).getPassed()).isTrue();
        assertThat(LEDGER_CALLS).containsExactly("/internal/portfolio/u-old/summary");
    }

    @Test
    void withoutCacheAndLedgerTheCheckIsUnavailable() {
        assertThatThrownBy(() -> check(order("u-down", Side.BUY)))
                .isInstanceOfSatisfying(
                        StatusRuntimeException.class,
                        e -> assertThat(e.getStatus().getCode()).isEqualTo(Status.Code.UNAVAILABLE));
        // Sells do not need the figures.
        assertThat(check(order("u-down", Side.SELL)).getPassed()).isTrue();
    }

    @Test
    void resetOrdersSkipBothRules() {
        cache("u-reset", "1000", "1000", "-999", today, Map.of("BTC", "1000"));

        CheckRequest reset = order("u-reset", Side.BUY).toBuilder()
                .setSource(OrderSource.RESET)
                .build();
        assertThat(check(reset).getPassed()).isTrue();
    }

    void cache(String userId, String initialFunds, String equity, String pnl, String day, Map<String, String> values) {
        Map<String, String> fields = new HashMap<>();
        fields.put("initialFunds", initialFunds);
        fields.put("equity", equity);
        fields.put("realizedPnlToday", pnl);
        fields.put("day", day);
        values.forEach((asset, value) -> fields.put("value:" + asset, value));
        redis.opsForHash().putAll("pf:summary:" + userId, fields);
    }

    String summaryJson(String userId, String initialFunds, String equity, String pnl, Map<String, String> values) {
        StringBuilder assets = new StringBuilder();
        values.forEach((asset, value) -> assets.append(assets.isEmpty() ? "" : ",")
                .append('"')
                .append(asset)
                .append("\":\"")
                .append(value)
                .append('"'));
        return "{\"userId\":\"" + userId + "\",\"initialFunds\":\"" + initialFunds + "\",\"equity\":\"" + equity
                + "\",\"realizedPnlToday\":\"" + pnl + "\",\"day\":\"" + today
                + "\",\"asOf\":\"2026-12-09T08:00:00Z\",\"assetValues\":{" + assets + "}}";
    }

    static CheckRequest order(String userId, Side side) {
        return order(userId, side, "0.001");
    }

    static CheckRequest order(String userId, Side side, String qty) {
        return CheckRequest.newBuilder()
                .setUserId(userId)
                .setSymbol("BTC/USD")
                .setSide(side)
                .setType(OrderType.LIMIT)
                .setQty(qty)
                .setLimitPrice("50000")
                .setTif(TimeInForce.GTC)
                .setSource(OrderSource.MANUAL)
                .build();
    }

    CheckResponse check(CheckRequest request) {
        return risk.withDeadlineAfter(10, TimeUnit.SECONDS).check(request);
    }

    static void assertRejected(CheckResponse response, String rule) {
        assertThat(response.getPassed()).isFalse();
        assertThat(response.getRule()).isEqualTo(rule);
    }

    /** ledger's internal API and Keycloak's token endpoint, on one loopback server. */
    static HttpServer startLedger() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
            server.createContext(
                    "/token",
                    exchange -> respond(
                            exchange, 200, "{\"access_token\":\"svc\",\"token_type\":\"Bearer\",\"expires_in\":300}"));
            server.createContext("/internal/portfolio/", exchange -> {
                String path = exchange.getRequestURI().getPath();
                LEDGER_CALLS.add(path);
                String userId = path.substring("/internal/portfolio/".length(), path.length() - "/summary".length());
                String body = LEDGER_SUMMARIES.get(userId);
                if (body == null) {
                    respond(exchange, 500, "{\"code\":\"INTERNAL_ERROR\"}");
                } else {
                    respond(exchange, 200, body);
                }
            });
            server.start();
            return server;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static void respond(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }
}
