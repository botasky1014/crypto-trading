package com.cryptotrading.audit;

import static org.assertj.core.api.Assertions.assertThat;

import com.cryptotrading.audit.model.dto.ChainCheckResult;
import com.cryptotrading.audit.service.AuditLogService;
import com.cryptotrading.audit.service.ChainCheckService;
import com.cryptotrading.events.audit.AuditEvent;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

/**
 * scripts/audit-archive.sh against the test database (docker exec into the Testcontainers PostgreSQL): partitions
 * older than 12 full months are dumped and dropped, the chains then start at their anchors and still pass the check.
 * Records are written in past months by moving the service's clock.
 */
@SpringBootTest
@TestPropertySource(
        locations = "classpath:no-nacos.properties",
        properties = {
            "spring.kafka.listener.auto-startup=false",
            "spring.kafka.bootstrap-servers=localhost:1",
            "apicurio.registry.url=http://localhost:1/apis/registry/v3",
            "crypto-trading.outbox.enabled=false",
            "audit.chain-check.cron=-",
            "audit.partitions.cron=-"
        })
class ArchiveScriptIntegrationTest {

    /** Tests run in services/audit-service. */
    static final Path SCRIPT = Path.of("../../scripts/audit-archive.sh");

    static final YearMonth NOW = YearMonth.now(ZoneOffset.UTC);

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        AuditDatabase.properties().forEach((name, value) -> registry.add(name, () -> value));
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class Clocks {

        @Bean
        MovableClock clock() {
            return new MovableClock();
        }
    }

    @MockitoBean
    JwtDecoder jwtDecoder;

    @Autowired
    AuditLogService auditLog;

    @Autowired
    ChainCheckService chainCheck;

    @Autowired
    MovableClock clock;

    @TempDir
    Path out;

    final JdbcTemplate superuser = AuditDatabase.superuser();

    @BeforeEach
    void chainsOverSeveralMonths() {
        AuditDatabase.truncate();
        // Expired with 12 months kept: NOW-15 and NOW-13. Kept: NOW-2 and NOW.
        append(NOW.minusMonths(15), 3);
        append(NOW.minusMonths(13), 2);
        append(NOW.minusMonths(2), 2);
        clock.at(null);
        append(NOW, 2);
        assertThat(chainCheck.checkAll())
                .allSatisfy(result -> assertThat(result.ok()).isTrue());
    }

    @AfterEach
    void systemTime() {
        clock.at(null);
    }

    @Test
    void expiredPartitionsAreDumpedAndRemovedAndTheChainsStillPass() throws Exception {
        List<String> anchors = superuser.queryForList(
                "SELECT partition || ':' || seq || ':' || hash FROM audit_log"
                        + " WHERE recorded_at < ? AND (partition, seq) IN"
                        + " (SELECT partition, max(seq) FROM audit_log WHERE recorded_at < ? GROUP BY partition)"
                        + " ORDER BY partition",
                String.class,
                start(NOW.minusMonths(12)),
                start(NOW.minusMonths(12)));

        Run run = archive("archive");

        assertThat(run.exit()).as(run.output()).isZero();
        assertThat(partitionNames())
                .doesNotContain(name(NOW.minusMonths(15)), name(NOW.minusMonths(13)))
                .contains(name(NOW.minusMonths(2)), name(NOW));
        assertThat(out.resolve(name(NOW.minusMonths(15)) + ".dump")).isNotEmptyFile();
        assertThat(out.resolve(name(NOW.minusMonths(13)) + ".dump")).isNotEmptyFile();
        assertThat(superuser.queryForList(
                        "SELECT partition || ':' || seq || ':' || hash FROM audit_chain_anchor ORDER BY partition",
                        String.class))
                .isEqualTo(anchors)
                .hasSize(2);
        assertThat(count("SELECT count(*) FROM audit_log")).isEqualTo(4);
        assertThat(count("SELECT count(*) FROM audit_chain_seq")).isEqualTo(4);
        assertThat(count("SELECT count(*) FROM consumed_event")).isEqualTo(4);

        List<ChainCheckResult> results = chainCheck.checkAll();
        assertThat(results).allSatisfy(result -> assertThat(result.ok()).isTrue());
        assertThat(results.stream().mapToLong(ChainCheckResult::recordsChecked).sum())
                .isEqualTo(4);
        // Tampering after the anchor is still found.
        superuser.execute("SET session_replication_role = replica");
        superuser.update("UPDATE audit_log SET actor_id = 'mallory' WHERE recorded_at >= ?", start(NOW));
        superuser.execute("SET session_replication_role = origin");
        assertThat(chainCheck.checkAll())
                .anySatisfy(result -> assertThat(result.ok()).isFalse());
    }

    @Test
    void nothingChangesWithoutConfirmationOrInADryRun() throws Exception {
        Run dryRun = archive("", "--dry-run");
        assertThat(dryRun.exit()).as(dryRun.output()).isZero();
        assertThat(dryRun.output()).contains(name(NOW.minusMonths(15)) + ": 3 records");

        Run aborted = archive("no");
        assertThat(aborted.exit()).isNotZero();
        assertThat(aborted.output()).contains("aborted");

        assertThat(partitionNames()).contains(name(NOW.minusMonths(15)), name(NOW.minusMonths(13)));
        assertThat(count("SELECT count(*) FROM audit_log")).isEqualTo(9);
        assertThat(count("SELECT count(*) FROM audit_chain_anchor")).isZero();
    }

    @Test
    void brokenChainsAreNotArchived() throws Exception {
        superuser.execute("SET session_replication_role = replica");
        superuser.update("UPDATE audit_log SET actor_id = 'mallory' WHERE partition = 1 AND seq = 1");
        superuser.execute("SET session_replication_role = origin");
        assertThat(chainCheck.checkAll())
                .anySatisfy(result -> assertThat(result.ok()).isFalse());

        Run run = archive("archive");

        assertThat(run.exit()).isNotZero();
        assertThat(run.output()).contains("have no passed check");
        assertThat(count("SELECT count(*) FROM audit_log")).isEqualTo(9);
    }

    /** Records alternate between chains 0 and 1, mid-month in UTC. */
    private void append(YearMonth month, int records) {
        if (!month.equals(NOW)) {
            clock.at(month.atDay(15).atStartOfDay().toInstant(ZoneOffset.UTC));
        }
        for (int i = 0; i < records; i++) {
            AuditEvent event = AuditEvents.of("u-" + i);
            assertThat(auditLog.append(i % 2, event)).isTrue();
        }
    }

    private Run archive(String answer, String... extra) throws IOException, InterruptedException {
        List<String> command = new ArrayList<>(List.of(
                "bash",
                SCRIPT.toString(),
                "--container=" + AuditDatabase.POSTGRES.getContainerId(),
                "--db-user=" + AuditDatabase.POSTGRES.getUsername(),
                "--db-name=" + AuditDatabase.POSTGRES.getDatabaseName(),
                "--out=" + out));
        command.addAll(List.of(extra));
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        try (OutputStream stdin = process.getOutputStream()) {
            stdin.write((answer + "\n").getBytes(StandardCharsets.UTF_8));
        }
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertThat(process.waitFor(2, TimeUnit.MINUTES)).isTrue();
        return new Run(process.exitValue(), output);
    }

    record Run(int exit, String output) {}

    private List<String> partitionNames() {
        return superuser.queryForList(
                "SELECT c.relname FROM pg_inherits i JOIN pg_class c ON c.oid = i.inhrelid"
                        + " WHERE i.inhparent = 'audit.audit_log'::regclass",
                String.class);
    }

    private long count(String sql) {
        Long value = superuser.queryForObject(sql, Long.class);
        return value == null ? 0 : value;
    }

    private static java.sql.Timestamp start(YearMonth month) {
        return java.sql.Timestamp.from(month.atDay(1).atStartOfDay().toInstant(ZoneOffset.UTC));
    }

    private static String name(YearMonth month) {
        return "audit_log_" + month.format(DateTimeFormatter.ofPattern("yyyy_MM"));
    }

    /** The system clock unless moved to a fixed instant. */
    static final class MovableClock extends Clock {

        private volatile @Nullable Instant fixed;

        void at(@Nullable Instant instant) {
            this.fixed = instant;
        }

        @Override
        public Instant instant() {
            Instant at = fixed;
            return at == null ? Instant.now() : at;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            throw new UnsupportedOperationException();
        }
    }
}
