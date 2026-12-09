package com.cryptotrading.auditit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.cryptotrading.auditit.model.Wallet;
import com.cryptotrading.auditit.service.WalletService;
import com.cryptotrading.common.audit.AuditContext;
import com.cryptotrading.common.core.error.BusinessException;
import com.cryptotrading.events.EventClasses;
import com.cryptotrading.events.Topics;
import com.cryptotrading.events.audit.AuditEvent;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * Scenario 8 (P6-T02): the audit record lives and dies with the business change. Against PostgreSQL; delivery is
 * switched off, so every record stays in audit_outbox and is decoded from there (delivery: {@link
 * AuditDeliveryIntegrationTest}).
 */
@SpringBootTest(
        classes = AuditTestApplication.class,
        properties = {
            "crypto-trading.outbox.enabled=false",
            // A small pool: concurrent failures must not need a second connection per thread (P6-T04).
            "spring.datasource.hikari.maximum-pool-size=4",
            "spring.datasource.hikari.connection-timeout=5000"
        })
@AutoConfigureMockMvc
@Testcontainers
class AuditScenarioIntegrationTest {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(
            DockerImageName.parse("timescale/timescaledb:2.32.1-pg18").asCompatibleSubstituteFor("postgres"));

    @Autowired
    WalletService wallets;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    PlatformTransactionManager transactionManager;

    @Autowired
    MockMvc mvc;

    @BeforeAll
    static void trust() {
        EventClasses.trust();
    }

    @BeforeEach
    void clean() {
        SecurityContextHolder.clearContext();
        jdbc.execute("TRUNCATE wallet, audit_outbox RESTART IDENTITY");
    }

    @Test
    void successIsRecordedWithBeforeAndAfter() {
        Wallet wallet = wallets.create("u-1");
        wallets.deposit(wallet.id(), new BigDecimal("50"), "welcome bonus");

        List<AuditEvent> events = audit();
        assertThat(events).extracting(AuditEvent::getAction).containsExactly("WALLET_CREATE", "FUNDS_ALLOCATE");

        AuditEvent created = events.get(0);
        assertThat(created.getResourceId()).isEqualTo(Long.toString(wallet.id()));
        assertThat(created.getBefore()).isNull();
        assertThat(created.getAfter()).contains("\"balance\":\"100.");

        AuditEvent deposit = events.get(1);
        assertThat(deposit.getService()).isEqualTo("audit-it");
        assertThat(deposit.getProducer()).isEqualTo("audit-it");
        assertThat(deposit.getResourceType()).isEqualTo("WALLET");
        assertThat(deposit.getResult()).isEqualTo("SUCCESS");
        assertThat(deposit.getErrorCode()).isNull();
        assertThat(deposit.getActorType()).isEqualTo("SYSTEM");
        assertThat(deposit.getActorId()).isEqualTo("system:audit-it");
        assertThat(deposit.getReason()).isEqualTo("welcome bonus");
        assertThat(deposit.getBefore()).contains("\"balance\":\"100.");
        assertThat(deposit.getAfter()).contains("\"balance\":\"150.");
        assertThat(jdbc.queryForObject("SELECT msg_key FROM audit_outbox ORDER BY id DESC LIMIT 1", String.class))
                .isEqualTo("WALLET:" + wallet.id());
        assertThat(jdbc.queryForObject("SELECT DISTINCT topic FROM audit_outbox", String.class))
                .isEqualTo(Topics.AUDIT_EVENTS);
    }

    @Test
    void rollbackOfTheBusinessTransactionRemovesTheRecord() {
        Wallet wallet = wallets.create("u-1");
        jdbc.execute("TRUNCATE audit_outbox");

        // The audited method succeeds, then its caller's transaction rolls back.
        assertThatThrownBy(() -> new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
                    wallets.deposit(wallet.id(), new BigDecimal("50"), "bonus");
                    throw new IllegalStateException("caller fails");
                }))
                .hasMessage("caller fails");

        assertThat(balance(wallet.id())).isEqualByComparingTo("100");
        assertThat(audit()).isEmpty();
    }

    @Test
    void businessFailureRollsBackAndIsRecordedAsFailureSeparately() {
        Wallet wallet = wallets.create("u-1");
        jdbc.execute("TRUNCATE audit_outbox");

        assertThatThrownBy(() -> wallets.deposit(wallet.id(), new BigDecimal("-30"), "mistake"))
                .isInstanceOf(BusinessException.class);

        assertThat(balance(wallet.id())).isEqualByComparingTo("100");
        List<AuditEvent> events = audit();
        assertThat(events).singleElement().satisfies(event -> {
            assertThat(event.getResult()).isEqualTo("FAILURE");
            assertThat(event.getErrorCode()).isEqualTo("NEGATIVE_AMOUNT");
            assertThat(event.getBefore()).contains("\"balance\":\"100.");
            assertThat(event.getAfter()).isNull();
            assertThat(event.getReason()).isEqualTo("mistake");
        });
    }

    /**
     * P6-T04: the failure record of a call that started its own transaction is written after that transaction
     * returned its connection, so failures on more threads than the pool has connections do not starve each other.
     */
    @Test
    void concurrentFailuresDoNotExhaustThePool() throws Exception {
        Wallet wallet = wallets.create("u-1");
        jdbc.execute("TRUNCATE audit_outbox");
        int threads = 16;
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(threads);
        List<Future<Throwable>> outcomes = new ArrayList<>();
        try {
            for (int i = 0; i < threads; i++) {
                outcomes.add(executor.submit(() -> {
                    start.await();
                    try {
                        wallets.deposit(wallet.id(), new BigDecimal("-30"), "mistake");
                        return null;
                    } catch (RuntimeException e) {
                        return e;
                    }
                }));
            }
            start.countDown();
            for (Future<Throwable> outcome : outcomes) {
                assertThat(outcome.get(60, TimeUnit.SECONDS)).isInstanceOf(BusinessException.class);
            }
        } finally {
            executor.shutdownNow();
        }
        assertThat(audit())
                .hasSize(threads)
                .allSatisfy(event -> assertThat(event.getErrorCode()).isEqualTo("NEGATIVE_AMOUNT"));
    }

    /** Inside a transaction its caller started, the failure record is written in a transaction of its own at once. */
    @Test
    void failureInsideTheCallersTransactionIsStillRecorded() {
        Wallet wallet = wallets.create("u-1");
        jdbc.execute("TRUNCATE audit_outbox");

        assertThatThrownBy(() -> new TransactionTemplate(transactionManager)
                        .executeWithoutResult(status -> wallets.deposit(wallet.id(), new BigDecimal("-30"), "mistake")))
                .isInstanceOf(BusinessException.class);

        assertThat(audit())
                .extracting(e -> e.getResult() + ":" + e.getErrorCode())
                .containsExactly("FAILURE:NEGATIVE_AMOUNT");
    }

    /** failedWhen (P6-T04): a refusal that is stored, not thrown, commits and is recorded as FAILURE. */
    @Test
    void handledFailureCommitsAndIsRecordedAsFailure() {
        Wallet wallet = wallets.create("u-1");
        jdbc.execute("TRUNCATE audit_outbox");

        assertThat(wallets.withdraw(wallet.id(), new BigDecimal("500"))).isFalse();
        assertThat(wallets.withdraw(wallet.id(), new BigDecimal("30"))).isTrue();

        assertThat(balance(wallet.id())).isEqualByComparingTo("70");
        List<AuditEvent> events = audit();
        assertThat(events).hasSize(2);
        assertThat(events.get(0).getResult()).isEqualTo("FAILURE");
        assertThat(events.get(0).getErrorCode()).isEqualTo("INSUFFICIENT_BALANCE");
        assertThat(events.get(0).getAfter()).contains("\"balance\":\"100.");
        // The refusal was stored (the business transaction committed).
        assertThat(jdbc.queryForObject("SELECT note FROM wallet WHERE id = ?", String.class, wallet.id()))
                .isEqualTo("withdrawal refused");
        assertThat(events.get(1).getResult()).isEqualTo("SUCCESS");
        assertThat(events.get(1).getErrorCode()).isNull();
        assertThat(events.get(1).getAfter()).contains("\"balance\":\"70.");
    }

    @Test
    void failedAuditWriteRollsTheBusinessChangeBack() {
        Wallet wallet = wallets.create("u-1");
        jdbc.execute("ALTER TABLE audit_outbox RENAME TO audit_outbox_away");
        try {
            assertThatThrownBy(() -> wallets.deposit(wallet.id(), new BigDecimal("50"), "bonus"))
                    .hasMessageContaining("audit_outbox");
        } finally {
            jdbc.execute("ALTER TABLE audit_outbox_away RENAME TO audit_outbox");
        }
        assertThat(balance(wallet.id())).isEqualByComparingTo("100");
    }

    @Test
    void auditedMethodWithoutTransactionFailsBeforeItRuns() {
        Wallet wallet = wallets.create("u-1");

        assertThatThrownBy(() -> wallets.depositWithoutTransaction(wallet.id(), new BigDecimal("50")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("must run in a transaction");
        assertThat(balance(wallet.id())).isEqualByComparingTo("100");
    }

    @Test
    void deniedByTheSecurityLayerIsRecorded() throws Exception {
        Wallet wallet = wallets.create("u-1");
        jdbc.execute("TRUNCATE audit_outbox");

        mvc.perform(post("/api/admin/wallets/{id}/deposit", wallet.id())
                        .param("amount", "50")
                        .param("reason", "x")
                        .header("X-Forwarded-For", "203.0.113.7, 10.0.0.2")
                        .header("User-Agent", "it-browser")
                        .with(jwt().jwt(token -> token.subject("u-1"))
                                .authorities(new SimpleGrantedAuthority("ROLE_USER"))))
                .andExpect(status().isForbidden());

        assertThat(balance(wallet.id())).isEqualByComparingTo("100");
        assertThat(audit()).singleElement().satisfies(event -> {
            assertThat(event.getAction()).isEqualTo("ACCESS_DENIED");
            assertThat(event.getResourceType()).isEqualTo("ENDPOINT");
            assertThat(event.getResourceId()).isEqualTo("POST /api/admin/wallets/" + wallet.id() + "/deposit");
            assertThat(event.getResult()).isEqualTo("DENIED");
            assertThat(event.getErrorCode()).isEqualTo("FORBIDDEN");
            assertThat(event.getActorType()).isEqualTo("USER");
            assertThat(event.getActorId()).isEqualTo("u-1");
            assertThat(event.getClientIp()).isEqualTo("203.0.113.7");
            assertThat(event.getUserAgent()).isEqualTo("it-browser");
        });
    }

    @Test
    void deniedInsideAnAuditedMethodIsRecordedUnderItsAction() {
        Wallet wallet = wallets.create("u-1");
        jdbc.execute("TRUNCATE audit_outbox");
        signIn("u-2", "ROLE_USER");

        assertThatThrownBy(() -> wallets.depositOwnWallet(wallet.id(), new BigDecimal("50"), "u-2"))
                .isInstanceOf(AccessDeniedException.class);

        assertThat(audit()).singleElement().satisfies(event -> {
            assertThat(event.getAction()).isEqualTo("FUNDS_ALLOCATE");
            assertThat(event.getResult()).isEqualTo("DENIED");
            assertThat(event.getErrorCode()).isEqualTo("FORBIDDEN");
            assertThat(event.getActorId()).isEqualTo("u-2");
        });
    }

    @Test
    void userRequestCarriesActorAndRequestContext() throws Exception {
        Wallet wallet = wallets.create("u-1");
        jdbc.execute("TRUNCATE audit_outbox");

        mvc.perform(post("/api/wallets/{id}/deposit", wallet.id())
                        .param("amount", "5")
                        .header("X-Forwarded-For", "198.51.100.9")
                        .header("User-Agent", "it-browser")
                        .header("traceparent", "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01")
                        .with(jwt().jwt(token -> token.subject("u-1"))
                                .authorities(new SimpleGrantedAuthority("ROLE_USER"))))
                .andExpect(status().isOk());

        assertThat(audit()).singleElement().satisfies(event -> {
            assertThat(event.getResult()).isEqualTo("SUCCESS");
            assertThat(event.getActorType()).isEqualTo("USER");
            assertThat(event.getActorId()).isEqualTo("u-1");
            assertThat(event.getClientIp()).isEqualTo("198.51.100.9");
            assertThat(event.getUserAgent()).isEqualTo("it-browser");
            assertThat(event.getTraceId()).isEqualTo("4bf92f3577b34da6a3ce929d0e0e4736");
        });
    }

    @Test
    void adminServiceClientAndSystemActors() {
        Wallet wallet = wallets.create("u-1");
        jdbc.execute("TRUNCATE audit_outbox");

        signIn("a-1", "ROLE_ADMIN");
        wallets.deposit(wallet.id(), BigDecimal.ONE, "admin grant");
        SecurityContextHolder.clearContext();

        AuditContext.runAsSystem("system:wallet-job", () -> wallets.deposit(wallet.id(), BigDecimal.ONE, "job"));
        AuditContext.runOnBehalfOf("u-1", () -> wallets.deposit(wallet.id(), BigDecimal.ONE, "reset"));
        wallets.depositFor(wallet.id(), BigDecimal.ONE, "u-9");

        assertThat(audit())
                .extracting(AuditEvent::getActorType, AuditEvent::getActorId, AuditEvent::getOnBehalfOf)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("ADMIN", "a-1", null),
                        org.assertj.core.groups.Tuple.tuple("SYSTEM", "system:wallet-job", null),
                        org.assertj.core.groups.Tuple.tuple("SYSTEM", "system:audit-it", "u-1"),
                        org.assertj.core.groups.Tuple.tuple("SYSTEM", "system:audit-it", "u-9"));
    }

    @Test
    void snapshotsContainNoSecrets() {
        Wallet wallet = wallets.create("u-1");
        wallets.deposit(wallet.id(), new BigDecimal("50"), "bonus");
        assertThatThrownBy(() -> wallets.deposit(wallet.id(), new BigDecimal("-1"), "bad"));

        List<AuditEvent> events = audit();
        assertThat(events).hasSize(3);
        for (AuditEvent event : events) {
            for (String snapshot : new String[] {event.getBefore(), event.getAfter()}) {
                if (snapshot != null) {
                    assertThat(snapshot)
                            .contains("\"owner\":\"u-1\"")
                            .doesNotContain("apiSecret", "sk-live-123", "note", "private note");
                }
            }
        }
    }

    @Test
    void migrationIsTheLibraryFragment() throws IOException {
        // Tests run in libs/common-audit.
        assertThat(Files.readString(Path.of("src/integrationTest/resources/db/migration/V2__audit_outbox.sql")))
                .isEqualTo(Files.readString(Path.of("src/main/resources/db/fragments/audit_outbox.sql")));
    }

    private List<AuditEvent> audit() {
        return jdbc.query("SELECT payload FROM audit_outbox ORDER BY id", (rs, n) -> decode(rs.getBytes(1)));
    }

    private static AuditEvent decode(byte[] payload) {
        try {
            return AuditEvent.getDecoder().decode(payload);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private BigDecimal balance(long walletId) {
        return jdbc.queryForObject("SELECT balance FROM wallet WHERE id = ?", BigDecimal.class, walletId);
    }

    private static void signIn(String subject, String role) {
        Jwt jwt = Jwt.withTokenValue("t").header("alg", "none").subject(subject).build();
        SecurityContextHolder.getContext()
                .setAuthentication(new JwtAuthenticationToken(jwt, List.of(new SimpleGrantedAuthority(role))));
    }
}
