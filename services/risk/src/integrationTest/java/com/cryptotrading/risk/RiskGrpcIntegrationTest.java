package com.cryptotrading.risk;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.cryptotrading.api.risk.CheckRequest;
import com.cryptotrading.api.risk.CheckResponse;
import com.cryptotrading.api.risk.OrderSource;
import com.cryptotrading.api.risk.OrderType;
import com.cryptotrading.api.risk.RiskServiceGrpc;
import com.cryptotrading.api.risk.Side;
import com.cryptotrading.api.risk.TimeInForce;
import com.cryptotrading.events.audit.AuditEvent;
import com.cryptotrading.risk.client.AuditEventPublisher;
import com.redis.testcontainers.RedisContainer;
import io.grpc.ManagedChannel;
import io.grpc.ManagedChannelBuilder;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.grpc.test.autoconfigure.LocalGrpcServerPort;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.cloud.context.environment.EnvironmentChangeEvent;
import org.springframework.context.ApplicationContext;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

/**
 * RiskService.Check over a real gRPC connection, with the market data that market-data writes to Redis (asset
 * rules in {@code md:assets}, last price, order book) and the R05 counters in Redis.
 */
@SpringBootTest(properties = "spring.grpc.server.port=0")
@TestPropertySource(locations = "classpath:no-nacos.properties")
@Testcontainers
class RiskGrpcIntegrationTest {

    @Container
    @ServiceConnection
    static final RedisContainer REDIS = new RedisContainer(DockerImageName.parse("redis:8.8.4-alpine"));

    // As market-data writes it (JSON of AssetResponse).
    static final String BTC_RULES = """
            {"symbol":"BTC/USD","status":"ACTIVE","minOrderSize":"0.000022","qtyIncrement":"0.000000001",\
            "priceIncrement":"0.000000001","minOrderNotional":"10","updatedAt":"2026-12-07T00:00:00Z"}""";
    static final String ETH_RULES = """
            {"symbol":"ETH/USD","status":"ACTIVE","minOrderSize":0.0003,"qtyIncrement":1E-9,\
            "priceIncrement":1E-9,"minOrderNotional":null,"updatedAt":"2026-12-07T00:00:00Z"}""";

    @LocalGrpcServerPort
    int port;

    @Autowired
    StringRedisTemplate redis;

    @Autowired
    ApplicationContext context;

    @Autowired
    ConfigurableEnvironment environment;

    /** RISK_RULE_APPLIED records (P6-T05); the real one sends to Kafka. */
    @MockitoBean
    AuditEventPublisher auditPublisher;

    ManagedChannel channel;
    RiskServiceGrpc.RiskServiceBlockingStub risk;

    @BeforeEach
    void setUp() {
        Set<String> keys = redis.keys("*");
        if (!keys.isEmpty()) {
            redis.delete(keys);
        }
        redis.opsForHash().putAll("md:assets", Map.of("BTC/USD", BTC_RULES, "ETH/USD", ETH_RULES));
        redis.opsForHash().put("md:last:BTC/USD", "price", "50000");
        // The local cache may hold rules of an earlier test.
        redis.convertAndSend("md:assets:invalidate", "BTC/USD,ETH/USD,SOL/USD");
        channel = ManagedChannelBuilder.forAddress("localhost", port)
                .usePlaintext()
                .build();
        risk = RiskServiceGrpc.newBlockingStub(channel);
    }

    @AfterEach
    void tearDown() throws InterruptedException {
        environment.getPropertySources().remove("test-refresh");
        context.publishEvent(new EnvironmentChangeEvent(context, Set.of("risk.max-price-deviation")));
        channel.shutdownNow().awaitTermination(5, TimeUnit.SECONDS);
    }

    static CheckRequest limitBuy(String userId, UnaryOperator<CheckRequest.Builder> change) {
        return change.apply(CheckRequest.newBuilder()
                        .setUserId(userId)
                        .setSymbol("BTC/USD")
                        .setSide(Side.BUY)
                        .setType(OrderType.LIMIT)
                        .setQty("0.001")
                        .setLimitPrice("50000")
                        .setTif(TimeInForce.GTC)
                        .setSource(OrderSource.MANUAL))
                .build();
    }

    CheckResponse check(CheckRequest request) {
        return risk.withDeadlineAfter(5, TimeUnit.SECONDS).check(request);
    }

    @Test
    void passesAnOrderWithinTheRules() {
        CheckResponse response = check(limitBuy("u-pass", b -> b));

        assertThat(response.getPassed()).isTrue();
        assertThat(response.getRule()).isEmpty();
    }

    @Test
    void thePlanExamplesAreRejectedByR02AndR04() {
        // qty below min_order_size (and limit price far off, but R02 comes first).
        CheckResponse tooSmall =
                check(limitBuy("u-plan", b -> b.setQty("0.00001").setLimitPrice("1")));
        assertThat(tooSmall.getPassed()).isFalse();
        assertThat(tooSmall.getRule()).isEqualTo("R02");

        CheckResponse farOff = check(limitBuy("u-plan", b -> b.setQty("0.001").setLimitPrice("56000")));
        assertThat(farOff.getRule()).isEqualTo("R04");
        assertThat(farOff.getMessage()).contains("12%");
    }

    @Test
    void unknownPairsAreRejectedByR01() {
        assertThat(check(limitBuy("u-r01", b -> b.setSymbol("SOL/USD"))).getRule())
                .isEqualTo("R01");
    }

    @Test
    void numericJsonDecimalsAreReadToo() {
        redis.opsForHash().put("md:last:ETH/USD", "price", "3000");

        // 0.0002 ETH is below 0.0003; without minOrderNotional the 10 USD default applies.
        assertThat(check(limitBuy(
                                "u-eth",
                                b -> b.setSymbol("ETH/USD").setQty("0.0002").setLimitPrice("3000")))
                        .getRule())
                .isEqualTo("R02");
        assertThat(check(limitBuy(
                                "u-eth",
                                b -> b.setSymbol("ETH/USD").setQty("0.003").setLimitPrice("3000")))
                        .getRule())
                .isEqualTo("R02");
        assertThat(check(limitBuy(
                                "u-eth",
                                b -> b.setSymbol("ETH/USD").setQty("0.004").setLimitPrice("3000")))
                        .getPassed())
                .isTrue();
    }

    @Test
    void withoutALastPriceTheOrderBookIsTheReference() {
        redis.delete("md:last:BTC/USD");
        redis.opsForZSet().add("md:book:BTC/USD:asks", "60000:0.5", 60000);
        redis.opsForZSet().add("md:book:BTC/USD:asks", "61000:0.5", 61000);
        redis.opsForZSet().add("md:book:BTC/USD:bids", "40000:0.5", 40000);
        redis.opsForZSet().add("md:book:BTC/USD:bids", "39000:0.5", 39000);

        // A buy is compared with the best ask (60000), a sell with the best bid (40000).
        assertThat(check(limitBuy("u-book", b -> b.setLimitPrice("65000"))).getPassed())
                .isTrue();
        assertThat(check(limitBuy("u-book", b -> b.setLimitPrice("50000"))).getRule())
                .isEqualTo("R04");
        assertThat(check(limitBuy("u-book", b -> b.setSide(Side.SELL).setLimitPrice("43000")))
                        .getPassed())
                .isTrue();

        redis.delete(Set.of("md:book:BTC/USD:asks", "md:book:BTC/USD:bids"));
        // No market data at all: a limit order passes R04, a market order cannot be valued.
        assertThat(check(limitBuy("u-book", b -> b.setLimitPrice("50000"))).getPassed())
                .isTrue();
        CheckResponse market =
                check(limitBuy("u-book", b -> b.setType(OrderType.MARKET).clearLimitPrice()));
        assertThat(market.getRule()).isEqualTo("R04");
        assertThat(market.getMessage()).startsWith("NO_REFERENCE_PRICE");
        // A reset sell only goes through R01-R03.
        assertThat(check(limitBuy(
                                "u-book",
                                b -> b.setType(OrderType.MARKET)
                                        .clearLimitPrice()
                                        .setSide(Side.SELL)
                                        .setSource(OrderSource.RESET)))
                        .getPassed())
                .isTrue();
    }

    @Test
    void the31stOrderInAMinuteIsRejectedByR05() {
        for (int i = 0; i < 30; i++) {
            assertThat(check(limitBuy("u-rate", b -> b)).getPassed()).isTrue();
        }

        assertThat(check(limitBuy("u-rate", b -> b)).getRule()).isEqualTo("R05");
        // Another user has a counter of their own.
        assertThat(check(limitBuy("u-other", b -> b)).getPassed()).isTrue();
        assertThat(redis.keys("risk:cnt:u-rate:*"))
                .singleElement()
                .satisfies(key -> assertThat(redis.getExpire(key)).isBetween(1L, 120L));
    }

    /**
     * Key scenario 12, risk side (design.md 13, P5-T10): user A floods 60 orders at once while user B places 10. A
     * gets exactly 30 through and R05 for the rest; every one of B's passes, A's counter does not touch B's. order's
     * per-user Alpaca bucket is order's UserIsolationIntegrationTest.
     */
    @Test
    void aUserFloodingOrdersDoesNotStopAnotherUser() throws Exception {
        CountDownLatch start = new CountDownLatch(1);
        List<Future<CheckResponse>> flood = new ArrayList<>();
        List<Future<CheckResponse>> other = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(70)) {
            for (int i = 0; i < 70; i++) {
                String user = i % 7 == 6 ? "u-quiet" : "u-flood";
                Future<CheckResponse> result = pool.submit(() -> {
                    start.await();
                    return check(limitBuy(user, b -> b));
                });
                (user.equals("u-flood") ? flood : other).add(result);
            }
            start.countDown();
        }

        List<CheckResponse> floodResults = new ArrayList<>();
        for (Future<CheckResponse> result : flood) {
            floodResults.add(result.get());
        }
        assertThat(floodResults).hasSize(60);
        assertThat(floodResults.stream().filter(CheckResponse::getPassed)).hasSize(30);
        assertThat(floodResults.stream().filter(r -> !r.getPassed()))
                .hasSize(30)
                .allSatisfy(r -> assertThat(r.getRule()).isEqualTo("R05"));
        assertThat(other)
                .hasSize(10)
                .allSatisfy(result -> assertThat(result.get().getPassed()).isTrue());
    }

    @Test
    void changedRulesOfAPairApplyAfterTheInvalidation() {
        assertThat(check(limitBuy("u-inv", b -> b)).getPassed()).isTrue();

        redis.opsForHash().put("md:assets", "BTC/USD", BTC_RULES.replace("\"ACTIVE\"", "\"INACTIVE\""));
        redis.convertAndSend("md:assets:invalidate", "BTC/USD");

        await().atMost(Duration.ofSeconds(5))
                .untilAsserted(() ->
                        assertThat(check(limitBuy("u-inv", b -> b)).getRule()).isEqualTo("R01"));
    }

    @Test
    void ruleParametersChangeWithoutARestart() {
        CheckRequest request = limitBuy("u-refresh", b -> b.setLimitPrice("57500"));
        assertThat(check(request).getRule()).isEqualTo("R04");

        // What Nacos does on a change of risk.yaml: new property values, then an EnvironmentChangeEvent.
        environment
                .getPropertySources()
                .addFirst(new MapPropertySource("test-refresh", Map.of("risk.max-price-deviation", "0.2")));
        context.publishEvent(new EnvironmentChangeEvent(context, Set.of("risk.max-price-deviation")));

        assertThat(check(request).getPassed()).isTrue();
        ArgumentCaptor<AuditEvent> audit = ArgumentCaptor.forClass(AuditEvent.class);
        verify(auditPublisher).publish(audit.capture());
        assertThat(audit.getValue().getAction()).isEqualTo("RISK_RULE_APPLIED");
        assertThat(audit.getValue().getResourceType() + ":" + audit.getValue().getResourceId())
                .isEqualTo("RISK_CONFIG:risk.yaml");
        assertThat(audit.getValue().getActorType()).isEqualTo("SYSTEM");
        assertThat(audit.getValue().getActorId()).isEqualTo("system:risk");
        assertThat(audit.getValue().getBefore()).contains("\"max-price-deviation\":\"0.10\"");
        assertThat(audit.getValue().getAfter()).contains("\"max-price-deviation\":\"0.2\"");
        assertThat(audit.getValue().getReason()).contains("max-price-deviation").doesNotContain("max-orders");

        // A refresh that changes other properties records nothing.
        context.publishEvent(new EnvironmentChangeEvent(context, Set.of("risk.max-price-deviation")));
        verify(auditPublisher, times(1)).publish(any());
    }

    @Test
    void malformedRequestsAreInvalidArguments() {
        assertThatThrownBy(() -> check(limitBuy("u-bad", b -> b.setQty("abc"))))
                .isInstanceOfSatisfying(
                        StatusRuntimeException.class,
                        e -> assertThat(e.getStatus().getCode()).isEqualTo(Status.Code.INVALID_ARGUMENT));
    }

    @Test
    void redisErrorsAreUnavailable() {
        redis.delete("md:assets");
        redis.convertAndSend("md:assets:invalidate", "BTC/USD");
        // A Redis error (here WRONGTYPE) stands for any failure: no verdict without the rules.
        redis.opsForValue().set("md:assets", "not a hash");

        await().atMost(Duration.ofSeconds(5))
                .untilAsserted(() -> assertThatThrownBy(() -> check(limitBuy("u-down", b -> b)))
                        .isInstanceOfSatisfying(
                                StatusRuntimeException.class,
                                e -> assertThat(e.getStatus().getCode()).isEqualTo(Status.Code.UNAVAILABLE)));
    }
}
