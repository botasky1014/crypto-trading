package com.cryptotrading.common.leader.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.cryptotrading.common.leader.LeaderElection;
import com.cryptotrading.common.leader.LeaderGrantedEvent;
import com.cryptotrading.common.leader.LeaderRevokedEvent;
import com.cryptotrading.common.leader.LeaderState;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * Several instances of one service share a PostgreSQL database and elect a leader (design.md 5.2.2): one leader
 * at any time, the epoch grows with every election, a graceful shutdown hands over at once, a crashed leader is
 * replaced after the lock TTL.
 */
@Testcontainers
class LeaderElectionIntegrationTest {

    static final String ROLE = "leader-it";

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(
            DockerImageName.parse("timescale/timescaledb:2.32.1-pg18").asCompatibleSubstituteFor("postgres"));

    final List<ConfigurableApplicationContext> instances = new ArrayList<>();
    JdbcTemplate jdbc;

    @BeforeEach
    void clean() {
        jdbc = new JdbcTemplate(
                new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword()));
        // The schema is created by the first instance's Flyway; leftovers of other tests are removed.
        if (Boolean.TRUE.equals(jdbc.queryForObject("SELECT to_regclass('int_lock') IS NOT NULL", Boolean.class))) {
            jdbc.update("DELETE FROM int_lock");
        }
    }

    @AfterEach
    void stopAll() {
        instances.forEach(ConfigurableApplicationContext::close);
    }

    static List<String> settings(Duration lockTtl) {
        return List.of(
                "--spring.datasource.url=" + POSTGRES.getJdbcUrl(),
                "--spring.datasource.username=" + POSTGRES.getUsername(),
                "--spring.datasource.password=" + POSTGRES.getPassword(),
                "--spring.application.name=" + ROLE,
                "--crypto-trading.leader.lock-ttl=" + lockTtl.toMillis() + "ms",
                "--crypto-trading.leader.heartbeat=300ms",
                "--crypto-trading.leader.retry-interval=200ms",
                "--spring.main.banner-mode=off");
    }

    ConfigurableApplicationContext start(Duration lockTtl) {
        ConfigurableApplicationContext context = new SpringApplicationBuilder(LeaderTestApplication.class)
                .web(WebApplicationType.NONE)
                .run(settings(lockTtl).toArray(String[]::new));
        instances.add(context);
        return context;
    }

    static LeaderState state(ConfigurableApplicationContext context) {
        return context.getBean(LeaderState.class);
    }

    static List<LeaderTestApplication.Received> events(ConfigurableApplicationContext context) {
        return context.getBean(LeaderTestApplication.EventRecorder.class).events;
    }

    static long epoch(ConfigurableApplicationContext context) {
        return state(context).epoch().orElseThrow();
    }

    /** Checks for a while that at most one instance is leader and that it holds the only lock row. */
    void assertSingleLeaderFor(Duration duration, List<ConfigurableApplicationContext> contexts) {
        Instant end = Instant.now().plus(duration);
        while (Instant.now().isBefore(end)) {
            long leaders = contexts.stream().filter(c -> state(c).isLeader()).count();
            assertThat(leaders).isLessThanOrEqualTo(1);
            Integer locks = jdbc.queryForObject(
                    "SELECT count(*) FROM int_lock WHERE region = 'LEADER' AND expired_after > now() AT TIME ZONE 'UTC'",
                    Integer.class);
            assertThat(locks).isLessThanOrEqualTo(1);
        }
    }

    @Test
    void oneLeaderAndAGracefulShutdownHandsOverAtOnce() {
        // Long TTL: a handover before it ends can only come from the released lock.
        Duration ttl = Duration.ofSeconds(20);
        ConfigurableApplicationContext a = start(ttl);
        await().atMost(Duration.ofSeconds(10)).until(() -> state(a).isLeader());
        long first = epoch(a);
        ConfigurableApplicationContext b = start(ttl);

        assertSingleLeaderFor(Duration.ofSeconds(3), List.of(a, b));
        assertThat(state(b).isLeader()).isFalse();

        List<LeaderTestApplication.Received> eventsOfA = events(a);
        Instant shutdown = Instant.now();
        a.close();
        await().atMost(Duration.ofSeconds(5)).until(() -> state(b).isLeader());
        Duration takeover = Duration.between(shutdown, Instant.now());

        System.out.println("TAKEOVER graceful " + takeover.toMillis() + " ms (lock TTL " + ttl.toSeconds() + " s)");
        assertThat(takeover).isLessThan(Duration.ofSeconds(3));
        assertThat(epoch(b)).isEqualTo(first + 1);
        // The old leader stopped its work before the new one started.
        LeaderTestApplication.Received revoked = eventsOfA.getLast();
        assertThat(revoked.event()).isEqualTo(new LeaderRevokedEvent(ROLE, first));
        assertThat(revoked.at()).isBefore(events(b).getFirst().at());
        assertThat(events(b).getFirst().event()).isEqualTo(new LeaderGrantedEvent(ROLE, first + 1));
        Map<String, Object> row = jdbc.queryForMap("SELECT epoch, leader_id FROM leader_epoch WHERE role = ?", ROLE);
        assertThat(row.get("epoch")).isEqualTo(first + 1);
    }

    @Test
    void epochGrowsWithEveryElection() {
        Duration ttl = Duration.ofSeconds(5);
        ConfigurableApplicationContext a = start(ttl);
        ConfigurableApplicationContext b = start(ttl);
        await().atMost(Duration.ofSeconds(10)).until(() -> state(a).isLeader() || state(b).isLeader());

        for (int round = 0; round < 4; round++) {
            ConfigurableApplicationContext leader = state(a).isLeader() ? a : b;
            long before = epoch(leader);
            leader.getBean(LeaderElection.class).yieldLeadership();
            await().atMost(Duration.ofSeconds(10))
                    .until(() -> Stream.of(a, b).anyMatch(c -> state(c).epoch().orElse(0) > before));
            assertSingleLeaderFor(Duration.ofMillis(300), List.of(a, b));
        }

        List<Long> granted = Stream.concat(events(a).stream(), events(b).stream())
                .filter(received -> received.event() instanceof LeaderGrantedEvent)
                .sorted((x, y) -> x.at().compareTo(y.at()))
                .map(received -> ((LeaderGrantedEvent) received.event()).epoch())
                .toList();
        assertThat(granted).hasSizeGreaterThanOrEqualTo(5).isSorted().doesNotHaveDuplicates();
    }

    @Test
    void crashedLeaderIsReplacedAfterTheLockTtl() throws Exception {
        Duration ttl = Duration.ofSeconds(4);
        List<String> command = new ArrayList<>(List.of(
                ProcessHandle.current().info().command().orElse("java"),
                "-Xmx128m",
                "-cp",
                System.getProperty("java.class.path"),
                LeaderProcessMain.class.getName()));
        command.addAll(settings(ttl));
        Process crashing = new ProcessBuilder(command).redirectErrorStream(true).start();
        try {
            CompletableFuture<Long> grantedEpoch = new CompletableFuture<>();
            Thread.ofVirtual().start(() -> readGrantedEpoch(crashing, grantedEpoch));
            long first = grantedEpoch.get(60, TimeUnit.SECONDS);

            ConfigurableApplicationContext b = start(ttl);
            assertSingleLeaderFor(Duration.ofSeconds(1), List.of(b));
            assertThat(state(b).isLeader()).isFalse();

            Instant crash = Instant.now();
            crashing.destroyForcibly().waitFor(10, TimeUnit.SECONDS);
            await().atMost(ttl.plusSeconds(5)).until(() -> state(b).isLeader());
            Duration takeover = Duration.between(crash, Instant.now());

            System.out.println("TAKEOVER crash " + takeover.toMillis() + " ms (lock TTL " + ttl.toSeconds() + " s)");
            // The crashed leader did not release its lock: the takeover waits for the TTL.
            assertThat(takeover).isBetween(ttl.minusSeconds(2), ttl.plusSeconds(4));
            assertThat(epoch(b)).isEqualTo(first + 1);
        } finally {
            crashing.destroyForcibly();
        }
    }

    private static void readGrantedEpoch(Process process, CompletableFuture<Long> result) {
        Pattern granted = Pattern.compile("LEADER-GRANTED (\\d+)");
        try (BufferedReader reader =
                new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                Matcher matcher = granted.matcher(line);
                if (matcher.find()) {
                    result.complete(Long.parseLong(matcher.group(1)));
                }
            }
            result.completeExceptionally(new IllegalStateException("leader process ended without being elected"));
        } catch (java.io.IOException e) {
            result.completeExceptionally(e);
        }
    }
}
