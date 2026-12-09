package com.cryptotrading.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;

import com.cryptotrading.account.listener.LedgerEventsListener;
import com.cryptotrading.events.audit.AuditEvent;
import com.cryptotrading.events.ledger.BalanceChanged;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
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

/**
 * The whole service over HTTP against real PostgreSQL: security filter chain, controller, service,
 * MyBatis-Plus and Flyway. Only the JWT decoder is replaced: a bearer token {@code <sub>} is
 * accepted as a token of user {@code <sub>}.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Testcontainers
@TestPropertySource(locations = "classpath:no-nacos.properties")
class FirstVisitIntegrationTest {

    static final int CONCURRENT_REQUESTS = 16;
    static final ParameterizedTypeReference<Map<String, Object>> BODY = new ParameterizedTypeReference<>() {};

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = PostgresContainer.create();

    @LocalServerPort
    int port;

    /** ledger and Keycloak's token endpoint (P4-T05): the first visit also opens the account. */
    @DynamicPropertySource
    static void ledger(DynamicPropertyRegistry registry) {
        LedgerStub.register(registry);
    }

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    MeterRegistry meters;

    @Autowired
    LedgerEventsListener ledgerEvents;

    @MockitoBean
    JwtDecoder jwtDecoder;

    RestClient client;

    @BeforeEach
    void setUp() {
        client = RestClient.builder()
                .baseUrl("http://localhost:" + port)
                .defaultStatusHandler(HttpStatusCode::isError, (request, response) -> {})
                .build();
        given(jwtDecoder.decode(anyString())).willAnswer(call -> {
            String subject = call.getArgument(0);
            return Jwt.withTokenValue(subject)
                    .header("alg", "none")
                    .subject(subject)
                    .claim("preferred_username", "user-" + subject.substring(0, 8))
                    .claim("email", subject.substring(0, 8) + "@example.com")
                    .issuedAt(Instant.now())
                    .expiresAt(Instant.now().plusSeconds(300))
                    .build();
        });
    }

    private ResponseEntity<Map<String, Object>> me(String userId) {
        return client.get()
                .uri("/api/me")
                .header("Authorization", "Bearer " + userId)
                .retrieve()
                .toEntity(BODY);
    }

    private int count(String table, String userId) {
        Integer count =
                jdbc.queryForObject("SELECT count(*) FROM " + table + " WHERE user_id = ?", Integer.class, userId);
        return count == null ? 0 : count;
    }

    @Test
    void concurrentFirstVisitsCreateExactlyOneProfile() throws Exception {
        String userId = "1f2e3d4c-5b6a-4978-8a9b-0c1d2e3f4a5b";
        CountDownLatch start = new CountDownLatch(1);
        List<Callable<ResponseEntity<Map<String, Object>>>> calls = new ArrayList<>();
        for (int i = 0; i < CONCURRENT_REQUESTS; i++) {
            calls.add(() -> {
                start.await();
                return me(userId);
            });
        }

        List<ResponseEntity<Map<String, Object>>> responses = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(CONCURRENT_REQUESTS)) {
            List<Future<ResponseEntity<Map<String, Object>>>> futures = new ArrayList<>();
            for (Callable<ResponseEntity<Map<String, Object>>> call : calls) {
                futures.add(pool.submit(call));
            }
            start.countDown();
            for (Future<ResponseEntity<Map<String, Object>>> future : futures) {
                responses.add(future.get());
            }
        }

        assertThat(responses).allSatisfy(response -> {
            assertThat(response.getStatusCode().value()).isEqualTo(200);
            assertThat(response.getBody()).containsEntry("userId", userId);
        });
        // Every response shows the same profile (same creation time).
        assertThat(responses.stream().map(r -> r.getBody().get("createdAt")).distinct())
                .hasSize(1);
        assertThat(count("user_profile", userId)).isEqualTo(1);
        assertThat(count("user_preference", userId)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT created_by FROM user_profile WHERE user_id = ?", String.class, userId))
                .isEqualTo(userId);
    }

    @Test
    void preferencesArePersisted() {
        String userId = "2a3b4c5d-6e7f-4a8b-9c0d-1e2f3a4b5c6d";
        Map<String, Object> first = me(userId).getBody();
        assertThat(first).extractingByKey("preferences").isEqualTo(mapOf("RED_UP"));

        ResponseEntity<Map<String, Object>> updated = client.put()
                .uri("/api/me/preferences")
                .header("Authorization", "Bearer " + userId)
                .contentType(MediaType.APPLICATION_JSON)
                .body("""
                        {"language": "en-US", "theme": "DARK", "priceColor": "GREEN_UP"}
                        """)
                .retrieve()
                .toEntity(BODY);
        assertThat(updated.getStatusCode().value()).isEqualTo(200);

        Map<String, Object> again = me(userId).getBody();
        assertThat(again)
                .extractingByKey("preferences")
                .isEqualTo(Map.of("language", "en-US", "theme", "DARK", "priceColor", "GREEN_UP"));
        assertThat(again).containsEntry("createdAt", first.get("createdAt"));

        // P6-T04: the change is audited with the preferences before and after.
        assertThat(audit(userId))
                .filteredOn(event -> event.getAction().equals("PROFILE_UPDATE"))
                .singleElement()
                .satisfies(event -> {
                    assertThat(event.getResult()).isEqualTo("SUCCESS");
                    assertThat(event.getActorType()).isEqualTo("USER");
                    assertThat(event.getActorId()).isEqualTo(userId);
                    assertThat(event.getBefore()).contains("\"priceColor\":\"RED_UP\"", "\"theme\":null");
                    assertThat(event.getAfter()).contains("\"priceColor\":\"GREEN_UP\"", "\"theme\":\"DARK\"");
                });
    }

    private List<AuditEvent> audit(String userId) {
        return AuditRecords.of(jdbc, "USER_PROFILE", userId);
    }

    private List<AuditEvent> provisionRecords(String userId) {
        return audit(userId).stream()
                .filter(event -> event.getAction().equals("ACCOUNT_PROVISION"))
                .toList();
    }

    @Test
    void requestWithoutTokenIsRejectedBeforeAnyWrite() {
        ResponseEntity<Map<String, Object>> response =
                client.get().uri("/api/me").retrieve().toEntity(BODY);

        assertThat(response.getStatusCode().value()).isEqualTo(401);
        assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON);
        assertThat(response.getBody()).containsEntry("code", "UNAUTHORIZED");
    }

    private double provisions(String result) {
        Counter counter = meters.find("account.provision").tag("result", result).counter();
        return counter == null ? 0 : counter.count();
    }

    private String fundingStatus(String userId) {
        return jdbc.queryForObject("SELECT funding_status FROM user_profile WHERE user_id = ?", String.class, userId);
    }

    @Test
    void firstVisitOpensTheAccountOnceWithTheServiceToken() {
        String userId = "3b4c5d6e-0000-4000-8000-00000000f001";
        double funded = provisions("funded");

        assertThat(me(userId).getBody()).containsEntry("fundingStatus", "FUNDED");
        assertThat(me(userId).getBody()).containsEntry("fundingStatus", "FUNDED");

        // Asked once; later visits read the stored status.
        assertThat(LedgerStub.provisionCalls(userId)).isEqualTo(1);
        assertThat(fundingStatus(userId)).isEqualTo("FUNDED");
        assertThat(provisions("funded") - funded).isEqualTo(1);
        // P6-T04: one ACCOUNT_PROVISION record, PENDING before and FUNDED after.
        assertThat(provisionRecords(userId)).singleElement().satisfies(event -> {
            assertThat(event.getResult()).isEqualTo("SUCCESS");
            assertThat(event.getActorId()).isEqualTo(userId);
            assertThat(event.getBefore()).contains("\"fundingStatus\":\"PENDING\"");
            assertThat(event.getAfter()).contains("\"fundingStatus\":\"FUNDED\"");
        });
        // The call carried the client_credentials token of svc-account, not the user's token.
        assertThat(LedgerStub.PROVISION_CALLS.stream()
                        .filter(c -> c.getKey().equals(userId))
                        .map(Map.Entry::getValue))
                .allSatisfy(authorization -> assertThat(authorization).startsWith("Bearer svc-token-"));
    }

    @Test
    void concurrentFirstVisitsFundOnce() throws Exception {
        String userId = "3b4c5d6e-0000-4000-8000-00000000f002";
        double funded = provisions("funded");
        CountDownLatch start = new CountDownLatch(1);
        List<Future<ResponseEntity<Map<String, Object>>>> futures = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(CONCURRENT_REQUESTS)) {
            for (int i = 0; i < CONCURRENT_REQUESTS; i++) {
                futures.add(pool.submit(() -> {
                    start.await();
                    return me(userId);
                }));
            }
            start.countDown();
            for (Future<ResponseEntity<Map<String, Object>>> future : futures) {
                assertThat(future.get().getBody()).containsEntry("fundingStatus", "FUNDED");
            }
        }
        // ledger allocates once however often it is asked; the metric counts that one allocation.
        assertThat(provisions("funded") - funded).isEqualTo(1);
        assertThat(fundingStatus(userId)).isEqualTo("FUNDED");
    }

    @Test
    void platformShortOfUsdIsReportedAndNotAskedAgain() {
        String userId = "3b4c5d6e-0000-4000-8000-00000000f003";
        LedgerStub.insufficient(userId);
        double insufficient = provisions("insufficient_platform_funds");

        assertThat(me(userId).getBody()).containsEntry("fundingStatus", "INSUFFICIENT_PLATFORM_FUNDS");
        assertThat(me(userId).getBody()).containsEntry("fundingStatus", "INSUFFICIENT_PLATFORM_FUNDS");

        assertThat(LedgerStub.provisionCalls(userId)).isEqualTo(1);
        assertThat(provisions("insufficient_platform_funds") - insufficient).isEqualTo(1);
        assertThat(provisionRecords(userId)).singleElement().satisfies(event -> {
            assertThat(event.getResult()).isEqualTo("FAILURE");
            assertThat(event.getErrorCode()).isEqualTo("INSUFFICIENT_PLATFORM_FUNDS");
            assertThat(event.getAfter()).contains("\"fundingStatus\":\"INSUFFICIENT_PLATFORM_FUNDS\"");
        });
    }

    @Test
    void failingLedgerKeepsTheProfileAndTheNextVisitTriesAgain() {
        String userId = "3b4c5d6e-0000-4000-8000-00000000f004";
        LedgerStub.failNext(userId, 1);
        double errors = provisions("error");

        ResponseEntity<Map<String, Object>> first = me(userId);
        assertThat(first.getStatusCode().value()).isEqualTo(200);
        assertThat(first.getBody()).containsEntry("fundingStatus", "PENDING");
        assertThat(count("user_profile", userId)).isEqualTo(1);
        assertThat(provisions("error") - errors).isEqualTo(1);

        assertThat(me(userId).getBody()).containsEntry("fundingStatus", "FUNDED");
        assertThat(LedgerStub.provisionCalls(userId)).isEqualTo(2);
        // Both attempts are audited: the failed one with the profile left PENDING.
        assertThat(provisionRecords(userId))
                .extracting(AuditEvent::getResult, AuditEvent::getErrorCode)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("FAILURE", "LEDGER_UNAVAILABLE"),
                        org.assertj.core.groups.Tuple.tuple("SUCCESS", null));
    }

    /** The ALLOCATE event ledger writes for the user's side of a posting. */
    private static BalanceChanged allocated(UUID eventId, String userId, String asset, String delta) {
        return BalanceChanged.newBuilder()
                .setEventId(eventId)
                .setOccurredAt(Instant.now())
                .setProducer("ledger")
                .setUserId(userId)
                .setAsset(asset)
                .setAvailable(new BigDecimal(delta))
                .setFrozen(BigDecimal.ZERO)
                .setAvailableDelta(new BigDecimal(delta))
                .setFrozenDelta(BigDecimal.ZERO)
                .setBalanceVersion(2)
                .setTxId(UUID.randomUUID())
                .setEntryType("ALLOCATE")
                .setRefType("ADMIN")
                .setRefId("admin")
                .build();
    }

    @Test
    void adminTopUpFundsTheWaitingUserOnce() {
        String userId = "3b4c5d6e-0000-4000-8000-00000000f005";
        LedgerStub.insufficient(userId);
        assertThat(me(userId).getBody()).containsEntry("fundingStatus", "INSUFFICIENT_PLATFORM_FUNDS");

        // Other changes of the user do nothing.
        ledgerEvents.onBalanceChanged(allocated(UUID.randomUUID(), userId, "BTC", "1"));
        assertThat(fundingStatus(userId)).isEqualTo("INSUFFICIENT_PLATFORM_FUNDS");

        UUID eventId = UUID.randomUUID();
        ledgerEvents.onBalanceChanged(allocated(eventId, userId, "USD", "1000"));

        assertThat(me(userId).getBody()).containsEntry("fundingStatus", "FUNDED");
        assertThat(jdbc.queryForObject(
                        "SELECT count(*) FROM consumed_event WHERE consumer = 'account-funding' AND event_id = ?",
                        Long.class,
                        eventId))
                .isEqualTo(1);
        // Redelivered: skipped. ledger is not asked again: the admin's allocation was the funding.
        ledgerEvents.onBalanceChanged(allocated(eventId, userId, "USD", "1000"));
        assertThat(fundingStatus(userId)).isEqualTo("FUNDED");
        assertThat(LedgerStub.provisionCalls(userId)).isEqualTo(1);
    }

    @Test
    void allocationToAPendingUserLeavesTheOpeningToTheNextVisit() {
        String userId = "3b4c5d6e-0000-4000-8000-00000000f006";
        LedgerStub.failNext(userId, 1);
        assertThat(me(userId).getBody()).containsEntry("fundingStatus", "PENDING");

        ledgerEvents.onBalanceChanged(allocated(UUID.randomUUID(), userId, "USD", "50"));

        assertThat(fundingStatus(userId)).isEqualTo("PENDING");
        assertThat(me(userId).getBody()).containsEntry("fundingStatus", "FUNDED");
        assertThat(LedgerStub.provisionCalls(userId)).isEqualTo(2);
    }

    private static Map<String, Object> mapOf(String priceColor) {
        Map<String, Object> preferences = new HashMap<>();
        preferences.put("language", null);
        preferences.put("theme", null);
        preferences.put("priceColor", priceColor);
        return preferences;
    }
}
