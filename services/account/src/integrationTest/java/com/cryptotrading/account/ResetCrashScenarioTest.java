package com.cryptotrading.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.cryptotrading.account.ResetWorld.CrashPoint;
import com.cryptotrading.events.EventClasses;
import com.cryptotrading.events.audit.AuditEvent;
import com.redis.testcontainers.RedisContainer;
import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.Container.ExecResult;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * Key scenario 7, account part (design.md 13, P6-T08): a reset whose instance is killed ({@code kill -9}) after every
 * step is continued by the next instance's recovery job and finishes once, and the user stays blocked from trading
 * (Redis {@code account:status:{userId}}, which order checks, P6-T06) until the end.
 *
 * <p>account runs as separate processes from its own runtime classpath; ledger, order and strategy are {@link
 * ResetWorld} in this JVM, which kills the current process at the armed {@link CrashPoint}: when a step's first call
 * arrives (the step before is stored), or after the call did its work (the answer is lost, so the step runs again).
 * The reset is started as a stuck RUNNING row (the request path is covered by {@link AccountResetIntegrationTest}).
 * ledger's part (dust to PLATFORM, the invariants) is ledger's {@code ResetScenarioTest}; order's rejection of a
 * resetting user is order's {@code OrderPlacementIntegrationTest}.
 */
@Testcontainers
class ResetCrashScenarioTest {

    static final String USER = "c4a5e000-0000-4000-8000-0000000000c7";
    static final String MAIN_CLASS = "com.cryptotrading.account.AccountApplication";
    static final Duration CRASH_WITHIN = Duration.ofSeconds(90);

    /** In the order the reset reaches them: one crash per step. */
    static final List<CrashPoint> CRASHES = List.of(
            // after SET_STATUS
            CrashPoint.CANCEL_ALL_ARRIVED,
            // after CANCEL_ORDERS
            CrashPoint.BALANCES_ARRIVED,
            // within SELL_ASSETS: the sell placed and frozen, the answer lost
            CrashPoint.SELL_PLACED,
            // after SELL_ASSETS
            CrashPoint.LEDGER_RESET_ARRIVED,
            // within LEDGER_RESET: ledger reset the balances, the answer lost
            CrashPoint.LEDGER_RESET_APPLIED,
            // within PAUSE_STRATEGIES: paused, the answer lost
            CrashPoint.PAUSE_ALL_DONE);

    @Container
    static final PostgreSQLContainer POSTGRES = PostgresContainer.create();

    @Container
    static final RedisContainer REDIS = new RedisContainer(DockerImageName.parse("redis:8.8.4-alpine"));

    final List<ChildProcess> processes = new ArrayList<>();
    JdbcTemplate jdbc;

    @BeforeAll
    static void trust() {
        EventClasses.trust();
    }

    @BeforeEach
    void setUp() {
        ResetWorld.reset();
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
                POSTGRES.getJdbcUrl() + (POSTGRES.getJdbcUrl().contains("?") ? "&" : "?") + "currentSchema=account",
                POSTGRES.getUsername(),
                POSTGRES.getPassword());
        jdbc = new JdbcTemplate(dataSource);
    }

    @AfterEach
    void tearDown() {
        processes.reversed().forEach(ChildProcess::close);
    }

    ChildProcess startAccount(String name) {
        int port = ChildProcess.freePort();
        String classpath = System.getProperty("scenario.service-classpath");
        assertThat(classpath).as("system property scenario.service-classpath").isNotBlank();
        ChildProcess process = ChildProcess.start(
                name,
                port,
                List.of("-cp", classpath, MAIN_CLASS),
                List.of(
                        "--server.port=" + port,
                        "--spring.cloud.nacos.config.enabled=false",
                        "--spring.cloud.nacos.discovery.enabled=false",
                        "--spring.cloud.vault.enabled=false",
                        "--spring.config.on-not-found=ignore",
                        "--spring.datasource.url=" + POSTGRES.getJdbcUrl(),
                        "--spring.datasource.username=" + POSTGRES.getUsername(),
                        "--spring.datasource.password=" + POSTGRES.getPassword(),
                        "--spring.flyway.create-schemas=true",
                        "--spring.data.redis.host=" + REDIS.getHost(),
                        "--spring.data.redis.port=" + REDIS.getFirstMappedPort(),
                        "--spring.kafka.listener.auto-startup=false",
                        "--spring.kafka.bootstrap-servers=localhost:1",
                        "--apicurio.registry.url=http://localhost:1/apis/registry/v3",
                        // Audit records stay in audit_outbox, where the test reads them.
                        "--crypto-trading.outbox.enabled=false",
                        "--crypto-trading.internal-client.client-secret=test-secret",
                        "--crypto-trading.internal-client.token-uri=http://127.0.0.1:"
                                + LedgerStub.SERVER.getAddress().getPort() + LedgerStub.TOKEN_PATH,
                        "--crypto-trading.internal-client.urls.ledger=" + ResetWorld.baseUrl(),
                        "--crypto-trading.internal-client.urls.order=" + ResetWorld.baseUrl(),
                        // PAUSE_STRATEGIES calls the stub too.
                        "--crypto-trading.internal-client.urls.strategy=" + ResetWorld.baseUrl(),
                        "--account.reset.poll-interval=100ms",
                        "--account.reset.stuck-after=2s",
                        "--account.reset.recovery-interval=1s",
                        "--spring.main.banner-mode=off"));
        processes.add(process);
        return process;
    }

    @Test
    void aResetKilledAfterEveryStepIsFinishedByTheNextInstance() {
        ResetWorld.balance(USER, "USD", "400.5");
        ResetWorld.balance(USER, "BTC", "0.5");
        // Below ETH's minimum order size: not sold, left for ledger's reset (dust to PLATFORM).
        ResetWorld.balance(USER, "ETH", "0.0001");
        ResetWorld.OPEN_ORDERS.put(USER, 2);
        redis(
                "HSET",
                "md:assets",
                "BTC/USD",
                AccountResetIntegrationTest.BTC_RULES,
                "ETH/USD",
                AccountResetIntegrationTest.ETH_RULES);

        AtomicReference<ChildProcess> current = new AtomicReference<>();
        List<String> stepsAtCrash = new ArrayList<>();
        for (int i = 0; i < CRASHES.size(); i++) {
            CrashPoint point = CRASHES.get(i);
            CountDownLatch crashed = new CountDownLatch(1);
            ResetWorld.arm(point, () -> {
                current.get().kill();
                crashed.countDown();
            });
            current.set(startAccount("account-" + i));
            if (i == 0) {
                startStuckReset();
            }
            awaitCrash(current.get(), crashed, point);
            stepsAtCrash.add(point + "@" + step());
            // Killed halfway: the user is still blocked from trading.
            assertThat(redis("EXISTS", "account:status:" + USER))
                    .as("status key at " + point)
                    .isEqualTo("1");
            assertThat(status()).isEqualTo("RUNNING");
        }

        startAccount("account-final");
        await().atMost(CRASH_WITHIN).until(() -> status().equals("DONE"));

        assertThat(stepsAtCrash)
                .containsExactly(
                        "CANCEL_ALL_ARRIVED@CANCEL_ORDERS",
                        "BALANCES_ARRIVED@SELL_ASSETS",
                        "SELL_PLACED@SELL_ASSETS",
                        "LEDGER_RESET_ARRIVED@LEDGER_RESET",
                        "LEDGER_RESET_APPLIED@LEDGER_RESET",
                        "PAUSE_ALL_DONE@PAUSE_STRATEGIES");
        // Every effect once, although steps ran again: one sell of the BTC (the second instance found it frozen and
        // waited for it), one ledger reset applied (repeated with the same reset id), the ETH dust not sold.
        assertThat(ResetWorld.ORDERS).hasSize(1);
        assertThat(ResetWorld.SELL_CALLS).singleElement().asString().startsWith(USER + " BTC/USD 0.5 ");
        assertThat(ResetWorld.APPLIED_RESETS).hasSize(1);
        assertThat(ResetWorld.RESET_CALLS).hasSize(2);
        assertThat(ResetWorld.PAUSE_CALLS).hasSize(2);
        assertThat(ResetWorld.available(USER, "USD")).isEqualByComparingTo("1000");
        assertThat(ResetWorld.available(USER, "BTC")).isEqualByComparingTo("0");
        assertThat(ResetWorld.available(USER, "ETH")).isEqualByComparingTo("0");
        // Trading allowed again, the profile ACTIVE and FUNDED, one finish record.
        assertThat(redis("EXISTS", "account:status:" + USER)).isEqualTo("0");
        assertThat(jdbc.queryForMap("SELECT status, funding_status FROM user_profile WHERE user_id = ?", USER))
                .containsEntry("status", "ACTIVE")
                .containsEntry("funding_status", "FUNDED");
        assertThat(jdbc.queryForObject("SELECT step_results FROM account_reset WHERE user_id = ?", String.class, USER))
                .contains(
                        "\"PAUSE_STRATEGIES\":\"strategies paused: 1\"",
                        "\"LEDGER_RESET\":\"FUNDED\"",
                        "\"FINISH\":\"done\"");
        List<AuditEvent> records = AuditRecords.of(jdbc, "ACCOUNT_RESET", USER);
        assertThat(records).singleElement().satisfies(finish -> {
            assertThat(finish.getReason()).isEqualTo("finished");
            assertThat(finish.getActorId()).isEqualTo("system:account-reset");
            assertThat(finish.getOnBehalfOf()).isEqualTo(USER);
        });
    }

    /** The profile and a RUNNING reset at its first step whose instance stopped a minute ago. */
    private void startStuckReset() {
        await().atMost(CRASH_WITHIN)
                .ignoreExceptions()
                .until(() -> jdbc.queryForObject(
                                "SELECT count(*) FROM information_schema.tables WHERE table_schema = 'account'"
                                        + " AND table_name = 'account_reset'",
                                Integer.class)
                        == 1);
        jdbc.update("""
                INSERT INTO user_profile (user_id, username, status, funding_status, created_at, created_by,
                    updated_at, updated_by)
                VALUES (?, 'carol', 'ACTIVE', 'FUNDED', now(), 'test', now(), 'test')
                """, USER);
        jdbc.update("""
                INSERT INTO account_reset (user_id, status, step, sell_round, before_balances, started_at,
                    heartbeat_at, created_at, created_by, updated_at, updated_by)
                VALUES (?, 'RUNNING', 'SET_STATUS', 0, '[]', now() - interval '1 minute',
                    now() - interval '1 minute', now(), 'test', now(), 'test')
                """, USER);
    }

    private static void awaitCrash(ChildProcess process, CountDownLatch crashed, CrashPoint point) {
        try {
            assertThat(crashed.await(CRASH_WITHIN.toSeconds(), TimeUnit.SECONDS))
                    .as(point + " not reached by " + process.name + ", see " + process.log)
                    .isTrue();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
        assertThat(process.isAlive()).isFalse();
    }

    private String step() {
        return jdbc.queryForObject("SELECT step FROM account_reset WHERE user_id = ?", String.class, USER);
    }

    private String status() {
        return jdbc.queryForObject("SELECT status FROM account_reset WHERE user_id = ?", String.class, USER);
    }

    private static String redis(String... command) {
        List<String> line = new ArrayList<>(List.of("redis-cli"));
        line.addAll(List.of(command));
        try {
            ExecResult result = REDIS.execInContainer(line.toArray(String[]::new));
            return result.getStdout().strip();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
