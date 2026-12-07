package com.cryptotrading.marketdata.bars;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;

import com.cryptotrading.events.marketdata.Bar;
import com.cryptotrading.events.marketdata.Timeframe;
import com.cryptotrading.marketdata.service.BarService;
import com.redis.testcontainers.RedisContainer;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.web.client.RestClient;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * Bars in TimescaleDB (P3-T07): the Flyway objects, idempotent storage, and the history and snapshot APIs over
 * HTTP. The listeners are not running; bars are stored through the service as the listeners would.
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "alpaca.key-id=test-key",
            "alpaca.secret-key=test-secret",
            "alpaca.trading-url=http://localhost:1",
            "alpaca.data-url=http://localhost:1",
            "market-data.assets.sync-at-startup=false",
            "crypto-trading.leader.enabled=false",
            "apicurio.registry.url=http://localhost:1/apis/registry/v3",
            "spring.kafka.listener.auto-startup=false",
            "spring.kafka.streams.auto-startup=false",
            "spring.flyway.create-schemas=true"
        })
@TestPropertySource(locations = "classpath:no-nacos.properties")
@Testcontainers
class BarsIntegrationTest {

    static final ParameterizedTypeReference<List<Map<String, Object>>> LIST = new ParameterizedTypeReference<>() {};
    static final ParameterizedTypeReference<Map<String, Object>> OBJECT = new ParameterizedTypeReference<>() {};
    static final Instant DAY_1 = Instant.parse("2026-12-05T00:00:00Z");

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(
            DockerImageName.parse("timescale/timescaledb:2.32.1-pg18").asCompatibleSubstituteFor("postgres"));

    @Container
    @ServiceConnection
    static final RedisContainer REDIS = new RedisContainer(DockerImageName.parse("redis:8.8.4-alpine"));

    @MockitoBean
    JwtDecoder jwtDecoder;

    @Autowired
    BarService bars;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    StringRedisTemplate redis;

    @LocalServerPort
    int port;

    RestClient client;

    @BeforeEach
    void setUp() {
        jdbc.update("DELETE FROM bar_1m");
        jdbc.update("DELETE FROM bar_agg");
        jdbc.update("""
                INSERT INTO asset_meta (symbol, status, min_order_size, qty_increment, price_increment, min_order_notional,
                                        created_at, created_by, updated_at, updated_by)
                VALUES ('BTC/USD', 'ACTIVE', 0.0001, 0.000000001, 0.000000001, 10, now(), 'it', now(), 'it'),
                       ('ETH/USD', 'ACTIVE', 0.001, 0.000000001, 0.000000001, 10, now(), 'it', now(), 'it')
                ON CONFLICT DO NOTHING
                """);
        given(jwtDecoder.decode(anyString()))
                .willAnswer(call -> Jwt.withTokenValue(call.getArgument(0))
                        .header("alg", "none")
                        .subject("8d3c5a4e-0b7f-4c1e-9a8b-2f6d1e0c3b4a")
                        .issuedAt(Instant.now())
                        .expiresAt(Instant.now().plusSeconds(300))
                        .build());
        client = RestClient.builder()
                .baseUrl("http://localhost:" + port)
                .defaultHeader("Authorization", "Bearer token")
                .defaultStatusHandler(HttpStatusCode::isError, (request, response) -> {})
                .build();
    }

    static Bar minute(Instant start, Random random) {
        return minute("BTC/USD", start, random);
    }

    static Bar minute(String symbol, Instant start, Random random) {
        BigDecimal open = BigDecimal.valueOf(45000 + random.nextInt(1000), 1);
        BigDecimal close = BigDecimal.valueOf(45000 + random.nextInt(1000), 1);
        return Bar.newBuilder()
                .setEventId(UUID.randomUUID())
                .setOccurredAt(start.plusSeconds(60))
                .setProducer("market-data")
                .setSymbol(symbol)
                .setTimeframe(Timeframe.M1)
                .setStartTime(start)
                .setOpen(open)
                .setHigh(open.max(close).add(BigDecimal.ONE))
                .setLow(open.min(close).subtract(BigDecimal.ONE))
                .setClose(close)
                .setVolume(BigDecimal.valueOf(random.nextInt(100000), 5))
                .setVwap(open)
                .setTradeCount((long) random.nextInt(9))
                .build();
    }

    ResponseEntity<List<Map<String, Object>>> get(String uri) {
        return client.get().uri(uri).retrieve().toEntity(LIST);
    }

    static BigDecimal decimal(Object value) {
        return new BigDecimal((String) value);
    }

    @Test
    void flywayCreatesTheHypertablesAndTheDailyContinuousAggregate() {
        assertThat(jdbc.queryForList(
                        "SELECT hypertable_name FROM timescaledb_information.hypertables ORDER BY 1", String.class))
                .containsExactly("bar_1m", "bar_agg");
        assertThat(jdbc.queryForList(
                        "SELECT view_name FROM timescaledb_information.continuous_aggregates", String.class))
                .containsExactly("bar_1d");
        assertThat(jdbc.queryForObject(
                        "SELECT count(*) FROM timescaledb_information.jobs WHERE hypertable_name IS NOT NULL"
                                + " AND proc_name = 'policy_refresh_continuous_aggregate'",
                        Integer.class))
                .isEqualTo(1);
    }

    @Test
    void sameMinuteTwiceIsStoredOnceWithTheLatestValues() {
        Bar first = minute(DAY_1, new Random(1));
        Bar again = Bar.newBuilder(first).setClose(new BigDecimal("99999")).build();

        bars.storeMinuteBar(first);
        bars.storeMinuteBar(again);

        assertThat(jdbc.queryForObject("SELECT count(*) FROM bar_1m", Integer.class))
                .isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT close FROM bar_1m", BigDecimal.class))
                .isEqualByComparingTo("99999");
    }

    /**
     * Uses its own pair (ETH/USD) and three complete past days. Past days are below the continuous aggregate's
     * watermark as soon as the refresh policy has run once (it may run at any time during the tests; here it runs on
     * purpose first): real-time aggregation then reads them only from the materialization, which is stale until the
     * next refresh, and a refresh never moves the watermark back. So past days are compared after refreshing their
     * range, and real-time aggregation is checked with today's bar, which the policy never materializes (its window
     * ends an hour ago, before the end of today's bucket).
     */
    @Test
    void historyOfMinutesHasNoGapsAndDailyBarsAgreeWithTheMinutes() {
        Instant today = Instant.now().truncatedTo(ChronoUnit.DAYS);
        Instant firstDay = today.minus(Duration.ofDays(4));
        bars.storeMinuteBar(minute("ETH/USD", firstDay.plus(Duration.ofDays(2)), new Random(9)));
        jdbc.execute("CALL public.run_job(" + refreshJob() + ")");
        jdbc.update("DELETE FROM bar_1m");
        Random random = new Random(3);
        List<Bar> minutes = new ArrayList<>();
        for (int i = 0; i < 3 * 1440; i++) {
            minutes.add(minute("ETH/USD", firstDay.plus(Duration.ofMinutes(i)), random));
        }
        minutes.forEach(bars::storeMinuteBar);
        Instant hour = firstDay.plus(Duration.ofHours(49));

        List<Map<String, Object>> oneHour = get("/api/market/ETH-USD/bars?tf=1m&from=" + hour + "&to="
                        + hour.plus(Duration.ofHours(1)))
                .getBody();
        assertThat(oneHour).hasSize(60);
        for (int i = 0; i < 60; i++) {
            assertThat(Instant.parse((String) oneHour.get(i).get("time"))).isEqualTo(hour.plus(Duration.ofMinutes(i)));
        }

        jdbc.update(
                "CALL public.refresh_continuous_aggregate('bar_1d', ?::timestamptz, ?::timestamptz)",
                firstDay.toString(),
                firstDay.plus(Duration.ofDays(3)).toString());
        String days = "/api/market/ETH-USD/bars?tf=1d&from=" + firstDay + "&to=" + firstDay.plus(Duration.ofDays(3));
        assertDailyBars(get(days).getBody(), minutes, firstDay, 3);

        // Today: real-time aggregation of minutes that are not materialized.
        long minutesToday = Math.max(1, Duration.between(today, Instant.now()).toMinutes());
        List<Bar> todayMinutes = new ArrayList<>();
        for (int i = 0; i < Math.min(minutesToday, 120); i++) {
            todayMinutes.add(minute("ETH/USD", today.plus(Duration.ofMinutes(i)), random));
        }
        todayMinutes.forEach(bars::storeMinuteBar);
        assertDailyBars(
                get("/api/market/ETH-USD/bars?tf=1d&from=" + today + "&to=" + today.plus(Duration.ofDays(1)))
                        .getBody(),
                todayMinutes,
                today,
                1);
    }

    int refreshJob() {
        Integer job = jdbc.queryForObject(
                "SELECT job_id FROM timescaledb_information.jobs WHERE proc_name = 'policy_refresh_continuous_aggregate'",
                Integer.class);
        return java.util.Objects.requireNonNull(job);
    }

    void assertDailyBars(List<Map<String, Object>> days, List<Bar> minutes, Instant firstDay, int count) {
        assertThat(days).hasSize(count);
        for (int d = 0; d < count; d++) {
            Instant dayStart = firstDay.plus(Duration.ofDays(d));
            List<Bar> ofDay = minutes.stream()
                    .filter(bar ->
                            bar.getStartTime().truncatedTo(ChronoUnit.DAYS).equals(dayStart))
                    .toList();
            Map<String, Object> day = days.get(d);
            assertThat(Instant.parse((String) day.get("time"))).isEqualTo(dayStart);
            assertThat(decimal(day.get("open")))
                    .isEqualByComparingTo(ofDay.getFirst().getOpen());
            assertThat(decimal(day.get("close")))
                    .isEqualByComparingTo(ofDay.getLast().getClose());
            assertThat(decimal(day.get("high")))
                    .isEqualByComparingTo(ofDay.stream()
                            .map(Bar::getHigh)
                            .max(BigDecimal::compareTo)
                            .orElseThrow());
            assertThat(decimal(day.get("low")))
                    .isEqualByComparingTo(ofDay.stream()
                            .map(Bar::getLow)
                            .min(BigDecimal::compareTo)
                            .orElseThrow());
            BigDecimal volume = ofDay.stream().map(Bar::getVolume).reduce(BigDecimal.ZERO, BigDecimal::add);
            assertThat(decimal(day.get("volume"))).isEqualByComparingTo(volume);
            BigDecimal weighted = ofDay.stream()
                    .map(bar -> bar.getVwap().multiply(bar.getVolume()))
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
            assertThat(decimal(day.get("vwap")).setScale(9, RoundingMode.HALF_EVEN))
                    .isEqualByComparingTo(weighted.divide(volume, 9, RoundingMode.HALF_EVEN));
            assertThat(((Number) day.get("tradeCount")).longValue())
                    .isEqualTo(ofDay.stream().mapToLong(Bar::getTradeCount).sum());
        }
    }

    @Test
    void aggregatedBarsAreStoredAndServed() {
        Bar fiveMinutes = Bar.newBuilder(minute(DAY_1, new Random(5)))
                .setTimeframe(Timeframe.M5)
                .build();
        bars.storeAggregatedBar(fiveMinutes);
        bars.storeAggregatedBar(
                Bar.newBuilder(fiveMinutes).setClose(new BigDecimal("46000")).build());
        // Minute bars sent to the aggregated store are ignored, and vice versa.
        bars.storeAggregatedBar(minute(DAY_1, new Random(6)));
        bars.storeMinuteBar(fiveMinutes);

        List<Map<String, Object>> served =
                get("/api/market/BTC-USD/bars?tf=5m&from=2026-12-05T00:00:00Z&to=2026-12-05T01:00:00Z")
                        .getBody();

        assertThat(served).hasSize(1);
        assertThat(decimal(served.getFirst().get("close"))).isEqualByComparingTo("46000");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM bar_1m", Integer.class))
                .isZero();
    }

    @Test
    void snapshotReadsTheLastPriceAndTheBookFromRedis() {
        redis.opsForHash()
                .putAll(
                        "md:last:BTC/USD",
                        Map.of(
                                "price", "45100.5",
                                "time", "2026-12-07T12:00:00.123456Z",
                                "open24h", "45000",
                                "change24h", "100.5",
                                "changePercent24h", "0.2233"));
        redis.opsForZSet().add("md:book:BTC/USD:bids", "45100:0.5", 45100);
        redis.opsForZSet().add("md:book:BTC/USD:bids", "45099.5:1.25", 45099.5);
        redis.opsForZSet().add("md:book:BTC/USD:asks", "45101:2", 45101);

        Map<String, Object> snapshot =
                client.get().uri("/api/market/BTC-USD/snapshot").retrieve().body(OBJECT);

        assertThat(snapshot)
                .containsEntry("symbol", "BTC/USD")
                .containsEntry("price", "45100.5")
                .containsEntry("time", "2026-12-07T12:00:00.123456Z")
                .containsEntry("changePercent24h", "0.2233");
        assertThat(snapshot.get("bids").toString()).isEqualTo("[{price=45100, size=0.5}, {price=45099.5, size=1.25}]");
        assertThat(snapshot.get("asks").toString()).isEqualTo("[{price=45101, size=2}]");
    }

    @Test
    void errorsHaveTheirCodes() {
        ResponseEntity<Map<String, Object>> unknown =
                client.get().uri("/api/market/XYZ-USD/bars").retrieve().toEntity(OBJECT);
        ResponseEntity<Map<String, Object>> badTimeframe =
                client.get().uri("/api/market/BTC-USD/bars?tf=2m").retrieve().toEntity(OBJECT);

        assertThat(unknown.getStatusCode().value()).isEqualTo(404);
        assertThat(unknown.getBody()).containsEntry("code", "SYMBOL_NOT_FOUND");
        assertThat(badTimeframe.getStatusCode().value()).isEqualTo(400);
        assertThat(badTimeframe.getBody()).containsEntry("code", "INVALID_TIMEFRAME");
    }
}
