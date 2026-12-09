package com.cryptotrading.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;

import com.cryptotrading.audit.model.dto.ChainCheckResult;
import com.cryptotrading.audit.service.AuditLogService;
import com.cryptotrading.audit.service.AuditPartitionService;
import com.cryptotrading.audit.service.ChainCheckService;
import com.cryptotrading.events.audit.AuditEvent;
import io.micrometer.core.instrument.MeterRegistry;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.JwtRequestPostProcessor;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

/**
 * Key scenario 9 (P6-T03) without Kafka (records are appended through the service, as the listener does): a record
 * tampered with by the database superuser is found by the manual check (gauge, log with partition and seq), the
 * service account cannot change records, concurrent writers of one chain do not fork it, partitions are created, and
 * the queries are restricted and audited.
 */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(
        locations = "classpath:no-nacos.properties",
        properties = {
            // No Kafka: the listener does not start, AUDIT_QUERY records stay in audit_outbox.
            "spring.kafka.listener.auto-startup=false",
            "spring.kafka.bootstrap-servers=localhost:1",
            "apicurio.registry.url=http://localhost:1/apis/registry/v3",
            "crypto-trading.outbox.enabled=false",
            // Jobs only by hand.
            "audit.chain-check.cron=-",
            "audit.partitions.cron=-"
        })
@ExtendWith(OutputCaptureExtension.class)
class HashChainIntegrationTest {

    static final String ALICE = "a11ce000-0000-4000-8000-000000000001";
    static final String BOB = "b0b00000-0000-4000-8000-000000000002";
    static final String ADMIN = "ad300000-0000-4000-8000-000000000003";

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        AuditDatabase.properties().forEach((name, value) -> registry.add(name, () -> value));
    }

    @MockitoBean
    JwtDecoder jwtDecoder;

    @Autowired
    AuditLogService auditLog;

    @Autowired
    ChainCheckService chainCheck;

    @Autowired
    AuditPartitionService partitions;

    @Autowired
    MockMvcTester mvc;

    @Autowired
    MeterRegistry meters;

    final JdbcTemplate superuser = AuditDatabase.superuser();

    @BeforeEach
    void empty() {
        AuditDatabase.truncate();
        chainCheck.refreshGauges();
    }

    @Test
    void tamperedRecordIsFoundByTheManualCheck(CapturedOutput output) {
        append(2, 5);
        append(4, 3);
        assertThat(check()).allSatisfy(result -> assertThat(result.ok()).isTrue());

        tamper("UPDATE audit_log SET after = '{\"status\":\"FILLED\"}' WHERE partition = 2 AND seq = 3");

        assertThat(mvc.post().uri("/api/admin/audit-chain/check").with(admin()))
                .hasStatusOk()
                .bodyJson()
                .extractingPath("$[?(@.partition == 2)]")
                .asArray()
                .singleElement()
                .satisfies(result -> assertThat(result.toString())
                        .contains("ok=false", "brokenSeq=3", "content does not match its hash"));
        assertThat(broken(2)).isEqualTo(1);
        assertThat(broken(4)).isZero();
        assertThat(output).contains("Audit hash chain of partition 2 is BROKEN at seq 3");
        assertThat(superuser.queryForList(
                        "SELECT broken_seq FROM audit_chain_check WHERE partition = 2 AND NOT ok", Long.class))
                .containsExactly(3L);
        // Every instance reports the latest result.
        chainCheck.refreshGauges();
        assertThat(broken(2)).isEqualTo(1);
    }

    @Test
    void deletedAndRewrittenRecordsAreFound() {
        append(1, 4);
        append(3, 4);
        tamper("DELETE FROM audit_log WHERE partition = 1 AND seq = 2");
        // A rewrite that recomputes the hash of its own record still breaks the next link.
        tamper("UPDATE audit_log SET actor_id = 'mallory', hash = repeat('a', 64) WHERE partition = 3 AND seq = 2");

        List<ChainCheckResult> results = chainCheck.checkAll();

        assertThat(result(results, 1).brokenSeq()).isEqualTo(2);
        assertThat(result(results, 1).detail()).startsWith("record missing");
        assertThat(result(results, 3).brokenSeq()).isEqualTo(2);
        assertThat(broken(1)).isEqualTo(1);
        assertThat(broken(3)).isEqualTo(1);
    }

    @Test
    void serviceAccountCannotChangeRecords() {
        append(0, 2);
        JdbcTemplate app = AuditDatabase.app();
        String partition = partitionName(YearMonth.now(ZoneOffset.UTC));

        // Grants: INSERT / SELECT only.
        assertDenied(app, "UPDATE audit_log SET actor_id = 'mallory'", "permission denied");
        assertDenied(app, "DELETE FROM audit_log", "permission denied");
        assertDenied(app, "UPDATE " + partition + " SET actor_id = 'mallory'", "permission denied");
        assertDenied(app, "DELETE FROM " + partition, "permission denied");
        assertDenied(app, "TRUNCATE audit_log", "permission denied");
        assertDenied(app, "DELETE FROM audit_chain_seq", "permission denied");
        assertDenied(app, "DELETE FROM audit_chain_head", "permission denied");
        assertDenied(app, "DROP TABLE " + partition, "must be owner");
        assertDenied(app, "ALTER TABLE audit_log DISABLE TRIGGER USER", "must be owner");
        assertDenied(app, "SET session_replication_role = replica", "permission denied");
        // Even the schema owner (Flyway only) is stopped by the append-only triggers.
        JdbcTemplate owner = AuditDatabase.owner();
        assertDenied(owner, "UPDATE audit_log SET actor_id = 'mallory'", "append-only");
        assertDenied(owner, "DELETE FROM audit_log", "append-only");
        assertDenied(owner, "TRUNCATE " + partition, "append-only");
        assertDenied(owner, "DELETE FROM audit_chain_seq", "append-only");

        assertThat(chainCheck.checkAll())
                .singleElement()
                .satisfies(result -> assertThat(result.ok()).isTrue());
    }

    @Test
    void grafanaReaderOnlyReadsMetadata() {
        append(0, 2);
        chainCheck.checkAll();
        JdbcTemplate reader = AuditDatabase.reader();

        // What the audit dashboard reads (P6-T10).
        assertThat(reader.queryForObject(
                        "SELECT count(*) FROM audit_log WHERE actor_id = ? AND result = 'SUCCESS'", Long.class, ALICE))
                .isEqualTo(2);
        assertThat(reader.queryForObject("SELECT count(*) FROM audit_chain_check WHERE ok", Long.class))
                .isEqualTo(1);
        // Not the snapshots, client IP or user agent (Grafana reads are not audited), not the service's own tables.
        assertDenied(reader, "SELECT before FROM audit_log", "permission denied");
        assertDenied(reader, "SELECT client_ip FROM audit_log", "permission denied");
        assertDenied(reader, "SELECT * FROM audit_log", "permission denied");
        assertDenied(reader, "SELECT * FROM audit_outbox", "permission denied");
        assertDenied(reader, "SELECT * FROM consumed_event", "permission denied");
        // Read-only: by default, and without the privileges if a session turns that off.
        assertDenied(
                reader,
                "INSERT INTO audit_chain_check (run_id, partition, ok, records_checked, last_seq)"
                        + " VALUES (gen_random_uuid(), 0, true, 0, 0)",
                "read-only transaction");
        reader.execute("SET default_transaction_read_only = off");
        assertDenied(
                reader,
                "INSERT INTO audit_chain_check (run_id, partition, ok, records_checked, last_seq)"
                        + " VALUES (gen_random_uuid(), 0, true, 0, 0)",
                "permission denied");
        assertDenied(reader, "UPDATE audit_log SET reason = 'x'", "permission denied");
        assertDenied(reader, "DELETE FROM audit_chain_check", "permission denied");
    }

    @Test
    void redeliveredEventIsStoredOnce() {
        AuditEvent event = AuditEvents.of(ALICE);

        assertThat(auditLog.append(5, event)).isTrue();
        assertThat(auditLog.append(5, event)).isFalse();
        // Redelivered to another partition after a repartition: still once.
        assertThat(auditLog.append(0, event)).isFalse();

        assertThat(count("SELECT count(*) FROM audit_log")).isEqualTo(1);
    }

    /** Two instances on one partition during a rebalance: the head lock serializes them, duplicates are skipped. */
    @Test
    void concurrentWritersDoNotForkTheChain() throws Exception {
        List<AuditEvent> events = new ArrayList<>();
        for (int i = 0; i < 120; i++) {
            events.add(AuditEvents.of(i % 2 == 0 ? ALICE : BOB));
        }
        List<Callable<Boolean>> writes = new ArrayList<>();
        // Every event twice, as two consumers would get it.
        for (AuditEvent event : events) {
            writes.add(() -> auditLog.append(0, event));
            writes.add(() -> auditLog.append(0, event));
        }
        try (ExecutorService pool = Executors.newFixedThreadPool(8)) {
            long stored = 0;
            for (Future<Boolean> write : pool.invokeAll(writes)) {
                stored += write.get() ? 1 : 0;
            }
            assertThat(stored).isEqualTo(events.size());
        }

        assertThat(count("SELECT count(*) FROM audit_log WHERE partition = 0")).isEqualTo(events.size());
        assertThat(count("SELECT count(DISTINCT event_id) FROM audit_log")).isEqualTo(events.size());
        assertThat(count("SELECT max(seq) FROM audit_chain_seq WHERE partition = 0"))
                .isEqualTo(events.size());
        assertThat(chainCheck.checkAll()).singleElement().satisfies(result -> {
            assertThat(result.ok()).isTrue();
            assertThat(result.recordsChecked()).isEqualTo(events.size());
        });
    }

    @Test
    void partitionsAreCreatedAheadAndBelongToTheOwner() {
        YearMonth now = YearMonth.now(ZoneOffset.UTC);
        // Flyway created this month's and next month's.
        assertThat(partitionNames()).contains(partitionName(now), partitionName(now.plusMonths(1)));

        Instant later = now.plusMonths(6).atDay(10).atStartOfDay().toInstant(ZoneOffset.UTC);
        partitions.ensureCurrentAndNext(later);
        partitions.ensureCurrentAndNext(later);

        String created = partitionName(now.plusMonths(6));
        assertThat(partitionNames()).contains(created, partitionName(now.plusMonths(7)));
        assertThat(superuser.queryForObject(
                        "SELECT tableowner FROM pg_tables WHERE schemaname = 'audit' AND tablename = ?",
                        String.class,
                        created))
                .isEqualTo(AuditDatabase.OWNER);
        assertDenied(AuditDatabase.owner(), "TRUNCATE " + created, "append-only");
        // The service account can only create partitions through the function.
        assertDenied(
                AuditDatabase.app(),
                "CREATE TABLE audit_log_2099_01 PARTITION OF audit_log"
                        + " FOR VALUES FROM ('2099-01-01') TO ('2099-02-01')",
                "permission denied");
    }

    @Test
    void adminSearchIsAuditedAndRefusedToUsers() throws IOException {
        auditLog.append(0, AuditEvents.of(ALICE));
        auditLog.append(1, AuditEvents.of(BOB));
        auditLog.append(
                2,
                AuditEvents.event("system:account-reset")
                        .setActorType("SYSTEM")
                        .setOnBehalfOf(ALICE)
                        .build());

        assertThat(mvc.get()
                        .uri("/api/admin/audit-logs?actorId={id}&action=ORDER_CREATE", ALICE)
                        .with(admin()))
                .hasStatusOk()
                .bodyJson()
                .satisfies(json -> {
                    assertThat(json).extractingPath("$.total").asNumber().isEqualTo(1);
                    assertThat(json).extractingPath("$.items[0].actorId").isEqualTo(ALICE);
                });
        assertThat(mvc.get()
                        .uri("/api/admin/audit-logs?resourceType=ORDER&size=2")
                        .with(admin()))
                .hasStatusOk()
                .bodyJson()
                .extractingPath("$.total")
                .asNumber()
                .isEqualTo(3);
        assertThat(mvc.get().uri("/api/admin/audit-logs").with(user(ALICE))).hasStatus(403);
        assertThat(mvc.post().uri("/api/admin/audit-chain/check").with(user(ALICE)))
                .hasStatus(403);
        assertThat(mvc.get().uri("/api/admin/audit-logs")).hasStatus(401);
        assertThat(mvc.get().uri("/api/admin/audit-logs?result=MAYBE").with(admin()))
                .hasStatus(400);

        List<AuditEvent> recorded = outbox();
        assertThat(recorded)
                .filteredOn(event -> event.getAction().equals("AUDIT_QUERY"))
                .satisfiesExactly(
                        first -> {
                            assertThat(first.getActorId()).isEqualTo(ADMIN);
                            assertThat(first.getResourceType()).isEqualTo("AUDIT_LOG");
                            assertThat(first.getResourceId()).isEqualTo("actorId=" + ALICE + ";action=ORDER_CREATE");
                            assertThat(first.getService()).isEqualTo("audit-service");
                            assertThat(first.getResult()).isEqualTo("SUCCESS");
                        },
                        second -> assertThat(second.getResourceId()).isEqualTo("resourceType=ORDER"));
        assertThat(recorded)
                .filteredOn(event -> event.getAction().equals("ACCESS_DENIED"))
                .hasSize(2)
                .allSatisfy(event -> assertThat(event.getActorId()).isEqualTo(ALICE));
    }

    @Test
    void activityShowsTheUsersOwnRecordsOnly() {
        auditLog.append(0, AuditEvents.of(ALICE));
        auditLog.append(1, AuditEvents.of(BOB));
        auditLog.append(
                2,
                AuditEvents.event("system:account-reset")
                        .setActorType("SYSTEM")
                        .setAction("ACCOUNT_RESET")
                        .setOnBehalfOf(ALICE)
                        .build());

        assertThat(mvc.get().uri("/api/me/activity").with(user(ALICE)))
                .hasStatusOk()
                .bodyJson()
                .satisfies(json -> {
                    assertThat(json).extractingPath("$.total").asNumber().isEqualTo(2);
                    // Newest first.
                    assertThat(json).extractingPath("$.items[0].action").isEqualTo("ACCOUNT_RESET");
                    assertThat(json).extractingPath("$.items[1].actorId").isEqualTo(ALICE);
                });
        assertThat(mvc.get().uri("/api/me/activity").with(user(BOB)))
                .hasStatusOk()
                .bodyJson()
                .extractingPath("$.total")
                .asNumber()
                .isEqualTo(1);
        assertThat(mvc.get().uri("/api/me/activity")).hasStatus(401);
    }

    private void append(int partition, int records) {
        for (int i = 0; i < records; i++) {
            assertThat(auditLog.append(partition, AuditEvents.of(ALICE))).isTrue();
        }
    }

    private List<ChainCheckResult> check() {
        return chainCheck.checkAll();
    }

    /** The database administrator, with the append-only triggers switched off for the session. */
    private void tamper(String sql) {
        superuser.execute("SET session_replication_role = replica");
        try {
            assertThat(superuser.update(sql)).isEqualTo(1);
        } finally {
            superuser.execute("SET session_replication_role = origin");
        }
    }

    private static ChainCheckResult result(List<ChainCheckResult> results, int partition) {
        return results.stream()
                .filter(result -> result.partition() == partition)
                .findFirst()
                .orElseThrow();
    }

    private double broken(int partition) {
        return meters.get("audit.chain.broken")
                .tag("partition", Integer.toString(partition))
                .gauge()
                .value();
    }

    private long count(String sql) {
        Long value = superuser.queryForObject(sql, Long.class);
        return value == null ? 0 : value;
    }

    private List<String> partitionNames() {
        return superuser.queryForList(
                "SELECT c.relname FROM pg_inherits i JOIN pg_class c ON c.oid = i.inhrelid"
                        + " WHERE i.inhparent = 'audit.audit_log'::regclass",
                String.class);
    }

    private static String partitionName(YearMonth month) {
        return "audit_log_" + month.format(DateTimeFormatter.ofPattern("yyyy_MM"));
    }

    private static void assertDenied(JdbcTemplate jdbc, String sql, String message) {
        assertThatThrownBy(() -> jdbc.execute(sql))
                .as(sql)
                .isInstanceOf(DataAccessException.class)
                .rootCause()
                .hasMessageContaining(message);
    }

    private List<AuditEvent> outbox() {
        return superuser.query("SELECT payload FROM audit_outbox ORDER BY id", (rs, row) -> {
            try {
                return AuditEvent.getDecoder().decode(rs.getBytes("payload"));
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        });
    }

    static JwtRequestPostProcessor admin() {
        return jwt().jwt(token -> token.subject(ADMIN))
                .authorities(new SimpleGrantedAuthority("ROLE_USER"), new SimpleGrantedAuthority("ROLE_ADMIN"));
    }

    static JwtRequestPostProcessor user(String id) {
        return jwt().jwt(token -> token.subject(id)).authorities(new SimpleGrantedAuthority("ROLE_USER"));
    }
}
