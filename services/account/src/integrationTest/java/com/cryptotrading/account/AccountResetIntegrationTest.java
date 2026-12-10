package com.cryptotrading.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;

import com.cryptotrading.account.service.ResetService;
import com.cryptotrading.events.EventClasses;
import com.cryptotrading.events.audit.AuditEvent;
import com.redis.testcontainers.RedisContainer;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.listener.PatternTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.JdkClientHttpRequestFactory;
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
 * The self-service reset (design.md 5.1.2, P6-T07) over HTTP against PostgreSQL and Redis, with ledger and order
 * stood in by {@link ResetWorld}: the whole saga, the 24-hour lock, sells that keep failing, the recovery of a reset
 * that stopped halfway, and the ACCOUNT_RESET records.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Testcontainers
@TestPropertySource(
        locations = "classpath:no-nacos.properties",
        properties = {
            "account.reset.poll-interval=50ms",
            // The tests call the recovery themselves.
            "account.reset.recovery-interval=1h"
        })
class AccountResetIntegrationTest {

    static final String ALICE = "a11ce000-0000-4000-8000-0000000000a1";
    static final Duration WAIT = Duration.ofSeconds(20);
    static final ParameterizedTypeReference<Map<String, Object>> BODY = new ParameterizedTypeReference<>() {};
    // As market-data writes them (AssetResponse JSON).
    static final String BTC_RULES = """
            {"symbol":"BTC/USD","status":"ACTIVE","minOrderSize":"0.000022","qtyIncrement":"0.000000001"}""";
    static final String ETH_RULES = """
            {"symbol":"ETH/USD","status":"ACTIVE","minOrderSize":0.0003,"qtyIncrement":1E-9}""";

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = PostgresContainer.create();

    @Container
    @ServiceConnection
    static final RedisContainer REDIS = new RedisContainer(DockerImageName.parse("redis:8.8.4-alpine"));

    @DynamicPropertySource
    static void stubs(DynamicPropertyRegistry registry) {
        ResetWorld.register(registry);
    }

    @LocalServerPort
    int port;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    StringRedisTemplate redis;

    @Autowired
    RedisConnectionFactory connections;

    @Autowired
    ResetService resets;

    @MockitoBean
    JwtDecoder jwtDecoder;

    RestClient client;
    RedisMessageListenerContainer pushes;
    final List<String> notices = new CopyOnWriteArrayList<>();

    @BeforeAll
    static void trust() {
        EventClasses.trust();
    }

    /**
     * Clears the tables. A saga of the previous test may still be writing (its retries outlive the test); when it
     * deadlocks with the TRUNCATE, PostgreSQL aborts one of them: try again after a pause, so the saga's step can
     * finish (the saga then stops on its missing row).
     */
    void truncate() throws InterruptedException {
        for (int attempt = 1; ; attempt++) {
            try {
                jdbc.execute("TRUNCATE account_reset, user_preference, user_profile, audit_outbox CASCADE");
                return;
            } catch (PessimisticLockingFailureException e) {
                if (attempt == 10) {
                    throw e;
                }
                Thread.sleep(200L * attempt);
            }
        }
    }

    @BeforeEach
    void setUp() throws InterruptedException {
        truncate();
        redis.getConnectionFactory().getConnection().serverCommands().flushAll();
        ResetWorld.reset();
        redis.opsForHash().putAll("md:assets", Map.of("BTC/USD", BTC_RULES, "ETH/USD", ETH_RULES));
        client = RestClient.builder()
                .requestFactory(new JdkClientHttpRequestFactory())
                .baseUrl("http://localhost:" + port)
                .defaultStatusHandler(HttpStatusCode::isError, (request, response) -> {})
                .build();
        given(jwtDecoder.decode(anyString())).willAnswer(call -> {
            String subject = call.getArgument(0);
            return Jwt.withTokenValue(subject)
                    .header("alg", "none")
                    .subject(subject)
                    .claim("preferred_username", "alice")
                    .issuedAt(Instant.now())
                    .expiresAt(Instant.now().plusSeconds(300))
                    .build();
        });
        pushes = new RedisMessageListenerContainer();
        pushes.setConnectionFactory(connections);
        pushes.addMessageListener(
                (message, pattern) ->
                        notices.add(new String(message.getBody(), java.nio.charset.StandardCharsets.UTF_8)),
                new PatternTopic("push:user:*"));
        pushes.afterPropertiesSet();
        pushes.start();
        // The first visit opens the account: 1,000 USD.
        assertThat(call("GET", "/api/me").getStatusCode().value()).isEqualTo(200);
    }

    @AfterEach
    void tearDown() throws Exception {
        if (pushes == null) {
            // setUp failed before creating it.
            return;
        }
        pushes.stop();
        pushes.destroy();
    }

    ResponseEntity<Map<String, Object>> call(String method, String path) {
        return client.method(org.springframework.http.HttpMethod.valueOf(method))
                .uri(path)
                .header("Authorization", "Bearer " + ALICE)
                .retrieve()
                .toEntity(BODY);
    }

    @SuppressWarnings("unchecked")
    Map<String, Object> latest() {
        return (Map<String, Object>)
                Objects.requireNonNull(call("GET", "/api/me/reset").getBody()).get("latest");
    }

    void awaitDone() {
        await().atMost(WAIT).until(() -> latest() != null && "DONE".equals(latest().get("status")));
    }

    String column(String column) {
        return jdbc.queryForObject(
                "SELECT " + column + " FROM account_reset WHERE user_id = ? ORDER BY id DESC LIMIT 1",
                String.class,
                ALICE);
    }

    @Test
    void aResetCancelsSellsAndRestoresTheOpeningUsd() {
        ResetWorld.balance(ALICE, "USD", "400.5");
        ResetWorld.balance(ALICE, "BTC", "0.5");
        // Below ETH's minimum order size: dust for PLATFORM.
        ResetWorld.balance(ALICE, "ETH", "0.0001");
        ResetWorld.OPEN_ORDERS.put(ALICE, 2);

        ResponseEntity<Map<String, Object>> started = call("POST", "/api/me/reset");

        assertThat(started.getStatusCode().value()).isEqualTo(202);
        assertThat(Objects.requireNonNull(started.getBody()).get("status")).isEqualTo("RUNNING");
        awaitDone();
        assertThat(latest()).containsEntry("fundingStatus", "FUNDED").containsEntry("step", "DONE");
        // Orders canceled (repeated until none was open), one sell of all the BTC, ETH left for ledger's reset.
        assertThat(ResetWorld.CANCEL_ALL_CALLS).hasSizeGreaterThanOrEqualTo(2);
        assertThat(ResetWorld.SELL_CALLS)
                .allSatisfy(sell -> assertThat(sell).startsWith(ALICE + " BTC/USD 0.5 "))
                .extracting(sell -> sell.substring(sell.lastIndexOf(' ')))
                .containsOnly(ResetWorld.SELL_CALLS
                        .get(0)
                        .substring(ResetWorld.SELL_CALLS.get(0).lastIndexOf(' ')));
        assertThat(ResetWorld.RESET_CALLS).contains(ALICE);
        assertThat(ResetWorld.available(ALICE, "USD")).isEqualByComparingTo("1000");
        assertThat(ResetWorld.available(ALICE, "ETH")).isEqualByComparingTo("0");
        // Trading allowed again, the user told, the profile ACTIVE.
        assertThat(redis.hasKey("account:status:" + ALICE)).isFalse();
        await().atMost(WAIT)
                .until(() -> notices.contains("{\"ch\":\"user:notice\",\"data\":{\"type\":\"RESET_DONE\"}}"));
        assertThat(Objects.requireNonNull(call("GET", "/api/me").getBody()))
                .containsEntry("status", "ACTIVE")
                .containsEntry("fundingStatus", "FUNDED");
        assertThat(column("step_results"))
                .contains(
                        "\"SELL_ASSETS.0\":\"BTC 0.5 #", "nothing left to sell after 1 round", "strategies paused: 1");
        assertThat(ResetWorld.PAUSE_CALLS).contains(ALICE);
        // ACCOUNT_RESET at the start (by the user) and at the end (by the reset), before = the balances before.
        List<AuditEvent> records = AuditRecords.of(jdbc, "ACCOUNT_RESET", ALICE);
        assertThat(records).hasSize(2);
        assertThat(records.get(0).getActorId()).isEqualTo(ALICE);
        assertThat(records.get(0).getReason()).isEqualTo("started");
        assertThat(records.get(0).getBefore()).contains("\"asset\":\"BTC\",\"available\":\"0.5\"");
        assertThat(records.get(0).getAfter())
                .contains("\"status\":\"RUNNING\"", "\"asset\":\"BTC\",\"available\":\"0.5\"");
        assertThat(records.get(1).getActorId()).isEqualTo("system:account-reset");
        assertThat(records.get(1).getOnBehalfOf()).isEqualTo(ALICE);
        assertThat(records.get(1).getBefore()).contains("\"asset\":\"BTC\",\"available\":\"0.5\"");
        assertThat(records.get(1).getAfter())
                .contains("\"status\":\"DONE\"", "\"asset\":\"USD\",\"available\":\"1000\"");
    }

    @Test
    void aSecondResetWithin24HoursIsTooSoon() {
        call("POST", "/api/me/reset");
        awaitDone();

        ResponseEntity<Map<String, Object>> again = call("POST", "/api/me/reset");

        assertThat(again.getStatusCode().value()).isEqualTo(429);
        Map<String, Object> problem = Objects.requireNonNull(again.getBody());
        assertThat(problem).containsEntry("code", "RESET_TOO_SOON");
        Instant next = Instant.parse((String) problem.get("nextAvailableAt"));
        assertThat(next)
                .isBetween(
                        Instant.now().plus(Duration.ofHours(23)), Instant.now().plus(Duration.ofHours(24)));
        assertThat(Objects.requireNonNull(call("GET", "/api/me/reset").getBody())
                        .get("nextAvailableAt"))
                .isNotNull();
        assertThat(redis.getExpire("account:reset-lock:" + ALICE)).isBetween(86_000L, 86_400L);
    }

    @Test
    void sellsThatKeepFailingAreRetriedThenLeftForPlatform() {
        ResetWorld.balance(ALICE, "BTC", "0.25");
        ResetWorld.REJECT_SELLS.add(ALICE);

        call("POST", "/api/me/reset");
        awaitDone();

        // Three rounds, each with its own order; what is left goes to PLATFORM in ledger's reset.
        assertThat(ResetWorld.SELL_CALLS).hasSize(3);
        assertThat(ResetWorld.SELL_CALLS.stream()
                        .map(s -> s.substring(s.lastIndexOf(' ')))
                        .distinct())
                .hasSize(3);
        assertThat(column("step_results")).contains("left for PLATFORM");
        assertThat(ResetWorld.available(ALICE, "BTC")).isEqualByComparingTo("0");
        assertThat(ResetWorld.available(ALICE, "USD")).isEqualByComparingTo("1000");
    }

    @Test
    void platformShortOfUsdFinishesWithInsufficientFunds() {
        ResetWorld.PLATFORM_SHORT.add(ALICE);

        call("POST", "/api/me/reset");
        awaitDone();

        assertThat(latest()).containsEntry("fundingStatus", "INSUFFICIENT_PLATFORM_FUNDS");
        assertThat(Objects.requireNonNull(call("GET", "/api/me").getBody()))
                .containsEntry("fundingStatus", "INSUFFICIENT_PLATFORM_FUNDS");
    }

    @Test
    void aResetThatStoppedHalfwayIsContinuedByTheRecovery() {
        // A reset whose instance died after the sells: the key is set, the heartbeat old.
        ResetWorld.balance(ALICE, "USD", "1234");
        redis.opsForValue().set("account:status:" + ALICE, "RESETTING");
        jdbc.update("UPDATE user_profile SET status = 'RESETTING' WHERE user_id = ?", ALICE);
        jdbc.update("""
                INSERT INTO account_reset (user_id, status, step, sell_round, before_balances, started_at,
                    heartbeat_at, created_at, created_by, updated_at, updated_by)
                VALUES (?, 'RUNNING', 'LEDGER_RESET', 1, '[]', now() - interval '10 minutes',
                    now() - interval '6 minutes', now(), 'test', now(), 'test')
                """, ALICE);

        resets.resumeStuck();

        awaitDone();
        assertThat(ResetWorld.RESET_CALLS).containsExactly(ALICE);
        assertThat(ResetWorld.CANCEL_ALL_CALLS).isEmpty();
        assertThat(redis.hasKey("account:status:" + ALICE)).isFalse();
        assertThat(ResetWorld.available(ALICE, "USD")).isEqualByComparingTo("1000");
        // A running reset is returned as it is; a fresh one would be too soon anyway only with the lock.
        assertThat(call("POST", "/api/me/reset").getStatusCode().value()).isEqualTo(202);
    }

    @Test
    void anAccountNotOpenedCannotBeReset() {
        jdbc.update("UPDATE user_profile SET funding_status = 'PENDING' WHERE user_id = ?", ALICE);

        ResponseEntity<Map<String, Object>> response = call("POST", "/api/me/reset");

        assertThat(response.getStatusCode().value()).isEqualTo(409);
        assertThat(Objects.requireNonNull(response.getBody())).containsEntry("code", "ACCOUNT_NOT_OPENED");
        assertThat(redis.hasKey("account:reset-lock:" + ALICE)).isFalse();
    }
}
