package com.cryptotrading.marketdata.orderbook;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import com.cryptotrading.alpaca.client.AlpacaMarketDataApi;
import com.cryptotrading.alpaca.model.marketdata.LatestOrderbooks;
import com.cryptotrading.alpaca.model.marketdata.Orderbook;
import com.cryptotrading.alpaca.model.marketdata.PriceLevel;
import com.cryptotrading.alpaca.model.stream.OrderbookUpdate;
import com.cryptotrading.common.kafka.EventHeaders;
import com.cryptotrading.common.leader.LeaderState;
import com.cryptotrading.events.marketdata.OrderBookSnapshot;
import com.cryptotrading.marketdata.job.OrderBookCheckJob;
import com.redis.testcontainers.RedisContainer;
import io.micrometer.core.instrument.MeterRegistry;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.IntStream;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ZSetOperations.TypedTuple;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * Order books on the Leader (design.md 5.2.4) against real Redis and PostgreSQL: the books are fed like the
 * stream would; Kafka, the Alpaca REST client and the leadership are mocks.
 */
@SpringBootTest(
        properties = {
            "alpaca.key-id=test-key",
            "alpaca.secret-key=test-secret",
            "alpaca.trading-url=http://localhost:1",
            "alpaca.data-url=http://localhost:1",
            "market-data.assets.sync-at-startup=false",
            "crypto-trading.leader.enabled=false",
            "apicurio.registry.url=http://localhost:1/apis/registry/v3",
            // No Kafka here: listeners and the bar aggregation (Kafka Streams) do not start.
            "spring.kafka.listener.auto-startup=false",
            "spring.kafka.streams.auto-startup=false",
            "spring.flyway.create-schemas=true"
        })
@TestPropertySource(locations = "classpath:no-nacos.properties")
@Testcontainers
@Import(OrderBookIntegrationTest.Leadership.class)
class OrderBookIntegrationTest {

    /** Leadership switched by the test (the election itself is off). */
    static class TestLeaderState extends LeaderState {

        volatile OptionalLong epoch = OptionalLong.empty();

        TestLeaderState() {
            super("market-data");
        }

        @Override
        public boolean isLeader() {
            return epoch.isPresent();
        }

        @Override
        public OptionalLong epoch() {
            return epoch;
        }
    }

    @TestConfiguration
    static class Leadership {

        @Bean
        TestLeaderState leaderState() {
            return new TestLeaderState();
        }
    }

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(
            DockerImageName.parse("timescale/timescaledb:2.32.1-pg18").asCompatibleSubstituteFor("postgres"));

    @Container
    @ServiceConnection
    static final RedisContainer REDIS = new RedisContainer(DockerImageName.parse("redis:8.8.4-alpine"));

    @Autowired
    TestLeaderState leader;

    @MockitoBean
    KafkaTemplate<String, Object> kafka;

    @MockitoBean
    AlpacaMarketDataApi marketDataApi;

    @Autowired
    OrderBooks books;

    @Autowired
    OrderBookCheckJob checkJob;

    @Autowired
    StringRedisTemplate redis;

    @Autowired
    MeterRegistry meters;

    final List<ProducerRecord<String, Object>> sent = new CopyOnWriteArrayList<>();

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        books.clear();
        sent.clear();
        leader.epoch = OptionalLong.of(5);
        given(kafka.send(any(ProducerRecord.class))).willAnswer(call -> {
            sent.add(call.getArgument(0));
            return CompletableFuture.completedFuture(mock(SendResult.class));
        });
    }

    static PriceLevel level(String price, String size) {
        return new PriceLevel(new BigDecimal(price), new BigDecimal(size));
    }

    static List<PriceLevel> bids(int best, int count) {
        return IntStream.range(0, count)
                .mapToObj(i -> level(String.valueOf(best - i), "1." + i))
                .toList();
    }

    static List<PriceLevel> asks(int best, int count) {
        return IntStream.range(0, count)
                .mapToObj(i -> level(String.valueOf(best + i), "2." + i))
                .toList();
    }

    void snapshot(String symbol, List<PriceLevel> bids, List<PriceLevel> asks) {
        books.onOrderbook(new OrderbookUpdate(symbol, Instant.now(), bids, asks, true));
    }

    List<ProducerRecord<String, Object>> sentFor(String symbol) {
        return sent.stream().filter(record -> symbol.equals(record.key())).toList();
    }

    @Test
    void bestLevelsGoToRedisAndKafka() {
        snapshot("BTC/USD", bids(45000, 25), asks(45001, 25));

        await().atMost(Duration.ofSeconds(5)).until(() -> !sentFor("BTC/USD").isEmpty());

        List<TypedTuple<String>> redisBids =
                new ArrayList<>(redis.opsForZSet().reverseRangeWithScores("md:book:BTC/USD:bids", 0, -1));
        List<TypedTuple<String>> redisAsks =
                new ArrayList<>(redis.opsForZSet().rangeWithScores("md:book:BTC/USD:asks", 0, -1));
        assertThat(redisBids).hasSize(20);
        assertThat(redisBids.getFirst().getValue()).isEqualTo("45000:1.0");
        assertThat(redisBids.getLast().getValue()).isEqualTo("44981:1.19");
        assertThat(redisAsks).hasSize(20);
        assertThat(redisAsks.getFirst().getValue()).isEqualTo("45001:2.0");
        assertThat(redisAsks.getFirst().getScore()).isEqualTo(45001.0);

        ProducerRecord<String, Object> record = sentFor("BTC/USD").getFirst();
        assertThat(record.topic()).isEqualTo("md.orderbook");
        assertThat(EventHeaders.leaderEpoch(record.headers())).hasValue(5);
        OrderBookSnapshot event = (OrderBookSnapshot) record.value();
        assertThat(event.getBids()).hasSize(20);
        assertThat(event.getAsks()).hasSize(20);
        assertThat(event.getBids().getFirst().getPrice()).isEqualByComparingTo("45000");
        assertThat(event.getAsks().getFirst().getSize()).isEqualByComparingTo("2.0");
    }

    @Test
    void manyUpdatesArePublishedAboutEvery200Ms() throws InterruptedException {
        snapshot("ETH/USD", bids(3000, 5), asks(3001, 5));
        await().atMost(Duration.ofSeconds(5)).until(() -> !sentFor("ETH/USD").isEmpty());
        sent.clear();

        // 100 updates in about one second.
        Instant start = Instant.now();
        for (int i = 0; i < 100; i++) {
            books.onOrderbook(new OrderbookUpdate(
                    "ETH/USD", Instant.now(), List.of(level("3000", String.valueOf(i + 1))), List.of(), false));
            Thread.sleep(10);
        }
        Duration elapsed = Duration.between(start, Instant.now());
        Thread.sleep(300);

        long messages = sentFor("ETH/USD").size();
        long expected = elapsed.toMillis() / 200;
        assertThat(messages).isBetween(expected - 2, expected + 2);
        // The last message has the last state.
        OrderBookSnapshot last =
                (OrderBookSnapshot) sentFor("ETH/USD").getLast().value();
        assertThat(last.getBids().getFirst().getSize()).isEqualByComparingTo("100");
    }

    @Test
    void notLeaderPublishesNothing() throws InterruptedException {
        leader.epoch = OptionalLong.empty();

        snapshot("SOL/USD", bids(150, 3), asks(151, 3));
        Thread.sleep(600);

        assertThat(sentFor("SOL/USD")).isEmpty();
        assertThat(redis.hasKey("md:book:SOL/USD:bids")).isFalse();
    }

    @Test
    void checkRebuildsATamperedBookFromTheRestSnapshot() {
        List<PriceLevel> correctBids = bids(45000, 15);
        List<PriceLevel> correctAsks = asks(45001, 15);
        Instant restTime = Instant.parse("2026-12-06T12:00:00Z");
        given(marketDataApi.getLatestOrderbooks(anyCollection()))
                .willReturn(new LatestOrderbooks(Map.of(
                        "BTC/USD", new Orderbook(restTime, correctBids, correctAsks),
                        "ETH/USD", new Orderbook(restTime, bids(3000, 15), asks(3001, 15)))));
        snapshot("ETH/USD", bids(3000, 15), asks(3001, 15));
        // Tampered: bids 8 levels off (8 of the 10 best REST prices missing) and crossing the asks.
        snapshot("BTC/USD", bids(45008, 15), correctAsks);
        double failedBefore = failed("BTC/USD");

        checkJob.scheduledCheck();

        assertThat(failed("BTC/USD")).isEqualTo(failedBefore + 1);
        assertThat(failed("ETH/USD")).isZero();
        LocalOrderBook.Snapshot repaired = books.get("BTC/USD").orElseThrow().top(20);
        assertThat(repaired.bids()).isEqualTo(correctBids);
        assertThat(repaired.time()).isEqualTo(restTime);
        assertThat(repaired.isCrossed()).isFalse();
        // The repaired book is published like any change.
        await().atMost(Duration.ofSeconds(5))
                .until(() -> sentFor("BTC/USD").stream()
                        .map(record -> (OrderBookSnapshot) record.value())
                        .anyMatch(event ->
                                event.getBids().getFirst().getPrice().compareTo(new BigDecimal("45000")) == 0));
    }

    @Test
    void checkDoesNothingWhenNotLeader() {
        leader.epoch = OptionalLong.empty();
        snapshot("BTC/USD", bids(45008, 15), asks(45001, 15));

        checkJob.scheduledCheck();

        verifyNoInteractions(marketDataApi);
    }

    double failed(String symbol) {
        var counter =
                meters.find("md.orderbook.check.failed").tag("symbol", symbol).counter();
        return counter == null ? 0 : counter.count();
    }
}
