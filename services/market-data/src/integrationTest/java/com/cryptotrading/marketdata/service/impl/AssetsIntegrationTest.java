package com.cryptotrading.marketdata.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.cryptotrading.alpaca.client.AlpacaTradingApi;
import com.cryptotrading.alpaca.model.trading.Asset;
import com.cryptotrading.marketdata.job.AssetSyncJob;
import com.cryptotrading.marketdata.model.dto.AssetResponse;
import com.cryptotrading.marketdata.model.dto.AssetSyncResult;
import com.cryptotrading.marketdata.service.AssetService;
import com.redis.testcontainers.RedisContainer;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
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
 * Asset sync, the two-level cache and {@code GET /api/assets} against real PostgreSQL and Redis. Alpaca's
 * client is replaced by a mock (no network); the starter's rate limiter is real (Redis).
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "alpaca.key-id=test-key",
            "alpaca.secret-key=test-secret",
            // Nothing may reach a real endpoint even if the mock were missing.
            "alpaca.trading-url=http://localhost:1",
            "alpaca.data-url=http://localhost:1",
            "market-data.subscriptions=BTC/USD,ETH/USD,SOL/USD,LTC/USD,DOGE/USD",
            "market-data.assets.sync-at-startup=false",
            // Not leader: the market data stream (P3-T05) stays closed; Kafka is not used here.
            "crypto-trading.leader.enabled=false",
            "apicurio.registry.url=http://localhost:1/apis/registry/v3",
            // No Kafka here: listeners and the bar aggregation (Kafka Streams) do not start.
            "spring.kafka.listener.auto-startup=false",
            "spring.kafka.streams.auto-startup=false",
            "spring.flyway.create-schemas=true"
        })
@TestPropertySource(locations = "classpath:no-nacos.properties")
@Testcontainers
class AssetsIntegrationTest {

    static final ParameterizedTypeReference<List<Map<String, Object>>> LIST = new ParameterizedTypeReference<>() {};

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(
            DockerImageName.parse("timescale/timescaledb:2.32.1-pg18").asCompatibleSubstituteFor("postgres"));

    @Container
    @ServiceConnection
    static final RedisContainer REDIS = new RedisContainer(DockerImageName.parse("redis:8.8.4-alpine"));

    @MockitoBean
    AlpacaTradingApi alpaca;

    @MockitoBean
    JwtDecoder jwtDecoder;

    @Autowired
    AssetSyncJob job;

    @Autowired
    AssetService service;

    @Autowired
    AssetCache cache;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    StringRedisTemplate redis;

    @LocalServerPort
    int port;

    /** The five default pairs with the rules measured on the paper account (P2-T09), plus two to skip. */
    static List<Asset> alpacaAssets(String btcMinOrderSize) {
        return List.of(
                asset("BTC/USD", btcMinOrderSize),
                asset("ETH/USD", "0.000731853"),
                asset("SOL/USD", "0.016923337"),
                asset("LTC/USD", "0.030835646"),
                asset("DOGE/USD", "22.940515243"),
                asset("BTC/USDT", "0.0001"),
                asset("AAVE/USD", "0.01"));
    }

    static Asset asset(String symbol, String minOrderSize) {
        return new Asset(
                "id-" + symbol,
                "crypto",
                "CRYPTO",
                symbol,
                symbol,
                "active",
                true,
                true,
                new BigDecimal(minOrderSize),
                new BigDecimal("0.000000001"),
                new BigDecimal("0.000000001"));
    }

    /**
     * Releases the sync lock. Not by deleting the row: ShedLock's JDBC provider remembers that it inserted
     * the row and from then on only UPDATEs it, which would find nothing.
     */
    void releaseLock() {
        jdbc.update("UPDATE shedlock SET lock_until = locked_at");
    }

    @BeforeEach
    void reset() {
        releaseLock();
        jdbc.update("DELETE FROM asset_meta");
        redis.delete(redis.keys("md:asset:*"));
        redis.delete("md:assets");
        cache.evictLocal(cache.localSymbols());
        given(alpaca.listCryptoAssets()).willReturn(alpacaAssets("0.000022899"));
        given(jwtDecoder.decode(anyString()))
                .willAnswer(call -> Jwt.withTokenValue(call.getArgument(0))
                        .header("alg", "none")
                        .subject(call.getArgument(0))
                        .issuedAt(Instant.now())
                        .expiresAt(Instant.now().plusSeconds(300))
                        .build());
    }

    @Test
    void syncStoresUsdPairsAndTheApiReturnsTheSubscribedOnesInOrder() {
        AssetSyncResult result = job.syncOnce().orElseThrow();

        assertThat(result.inserted()).isEqualTo(6);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM asset_meta", Integer.class))
                .isEqualTo(6);

        ResponseEntity<List<Map<String, Object>>> response = RestClient.builder()
                .baseUrl("http://localhost:" + port)
                .defaultStatusHandler(HttpStatusCode::isError, (request, http) -> {})
                .build()
                .get()
                .uri("/api/assets")
                .header("Authorization", "Bearer 8d3c5a4e-0b7f-4c1e-9a8b-2f6d1e0c3b4a")
                .retrieve()
                .toEntity(LIST);
        assertThat(response.getStatusCode().value()).isEqualTo(200);
        List<Map<String, Object>> body = response.getBody();
        assertThat(body)
                .extracting(asset -> asset.get("symbol"))
                .containsExactly("BTC/USD", "ETH/USD", "SOL/USD", "LTC/USD", "DOGE/USD");
        Map<String, Object> btc = body.getFirst();
        assertThat(new BigDecimal((String) btc.get("minOrderSize"))).isEqualByComparingTo("0.000022899");
        assertThat(new BigDecimal((String) btc.get("qtyIncrement"))).isEqualByComparingTo("0.000000001");
        assertThat(new BigDecimal((String) btc.get("priceIncrement"))).isEqualByComparingTo("0.000000001");
        assertThat(new BigDecimal((String) btc.get("minOrderNotional"))).isEqualByComparingTo("10");
        assertThat(btc.get("status")).isEqualTo("ACTIVE");
    }

    @Test
    void onlyOneOfConcurrentSyncsRunsAndTheNextIsSkippedForTheMinimumInterval() throws Exception {
        clearInvocations(alpaca);
        int callers = 4;
        CountDownLatch start = new CountDownLatch(1);
        List<Callable<Optional<AssetSyncResult>>> calls = new ArrayList<>();
        for (int i = 0; i < callers; i++) {
            calls.add(() -> {
                start.await();
                return job.syncOnce();
            });
        }
        List<Optional<AssetSyncResult>> results = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(callers)) {
            List<Future<Optional<AssetSyncResult>>> futures =
                    calls.stream().map(pool::submit).toList();
            start.countDown();
            for (Future<Optional<AssetSyncResult>> future : futures) {
                results.add(future.get());
            }
        }

        assertThat(results).filteredOn(Optional::isPresent).hasSize(1);
        verify(alpaca, times(1)).listCryptoAssets();
        // Right after a run the lock is still held (lockAtLeastFor): a later call skips too.
        assertThat(job.syncOnce()).isEmpty();
        assertThat(jdbc.queryForMap("SELECT name, locked_by FROM shedlock")).containsEntry("name", "asset-sync");
    }

    @Test
    void readsGoThroughCaffeineThenRedisThenTheDatabase() {
        job.syncOnce();

        AssetResponse first = service.find("BTC/USD").orElseThrow();
        assertThat(redis.opsForValue().get("md:asset:BTC/USD")).contains("\"minOrderSize\":\"0.000022899");
        assertThat(redis.getExpire("md:asset:BTC/USD")).isPositive();

        // A change only in the database is not seen while the caches hold the pair.
        jdbc.update("UPDATE asset_meta SET min_order_size = 0.5 WHERE symbol = 'BTC/USD'");
        assertThat(service.find("BTC/USD")).contains(first);
        // Without the local entry, the Redis entry answers.
        service.evictLocal(List.of("BTC/USD"));
        assertThat(service.find("BTC/USD")).contains(first);
        // Without both, the database answers and Redis is filled again.
        service.evictLocal(List.of("BTC/USD"));
        redis.delete("md:asset:BTC/USD");
        assertThat(service.find("BTC/USD").orElseThrow().minOrderSize()).isEqualByComparingTo("0.5");
        assertThat(redis.hasKey("md:asset:BTC/USD")).isTrue();

        assertThat(service.find("XYZ/USD")).isEmpty();
    }

    @Test
    void syncChangeIsInvalidatedEverywhere() {
        job.syncOnce();
        service.find("BTC/USD");
        service.find("ETH/USD");
        assertThat(redis.hasKey("md:asset:BTC/USD")).isTrue();

        given(alpaca.listCryptoAssets()).willReturn(alpacaAssets("0.000021"));
        releaseLock();
        clearInvocations(alpaca);
        AssetSyncResult result = job.syncOnce().orElseThrow();

        assertThat(result.changedSymbols()).containsExactly("BTC/USD");
        assertThat(redis.hasKey("md:asset:BTC/USD")).isFalse();
        assertThat(redis.hasKey("md:asset:ETH/USD")).isTrue();
        assertThat(service.find("BTC/USD").orElseThrow().minOrderSize()).isEqualByComparingTo("0.000021");
    }

    @Test
    void syncPublishesEveryPairToTheHashThatRiskReads() {
        job.syncOnce();

        Map<Object, Object> hash = redis.opsForHash().entries("md:assets");
        assertThat(hash).containsOnlyKeys("BTC/USD", "ETH/USD", "SOL/USD", "LTC/USD", "DOGE/USD", "AAVE/USD");
        assertThat((String) hash.get("BTC/USD"))
                .contains("\"status\":\"ACTIVE\"")
                .contains("\"minOrderSize\":\"0.000022899000000000\"")
                .contains("\"minOrderNotional\":\"10");
        assertThat(redis.getExpire("md:assets")).isEqualTo(-1L);

        // A changed rule is in the hash before the invalidation goes out.
        given(alpaca.listCryptoAssets()).willReturn(alpacaAssets("0.000021"));
        releaseLock();
        job.syncOnce();
        assertThat((String) redis.opsForHash().get("md:assets", "BTC/USD"))
                .contains("\"minOrderSize\":\"0.000021000000000000\"");

        // The periodic publish restores the hash (e.g. after a Redis restart) and drops unknown pairs.
        redis.delete("md:assets");
        redis.opsForHash().put("md:assets", "OLD/USD", "{}");
        service.publishAll();
        assertThat(redis.opsForHash().keys("md:assets")).hasSize(6).doesNotContain("OLD/USD");
    }

    @Test
    void invalidationFromAnotherInstanceEvictsTheLocalEntry() {
        job.syncOnce();
        service.find("ETH/USD");
        assertThat(cache.localSymbols()).contains("ETH/USD");

        // What another instance's sync publishes after its commit.
        redis.convertAndSend("md:assets:invalidate", "ETH/USD,SOL/USD");

        await().atMost(Duration.ofSeconds(5)).until(() -> !cache.localSymbols().contains("ETH/USD"));
    }
}
