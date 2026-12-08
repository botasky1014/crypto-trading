package com.cryptotrading.order.failover;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.cryptotrading.events.EventClasses;
import com.cryptotrading.events.order.OrderEvent;
import com.redis.testcontainers.RedisContainer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * Key scenario 3, order part (design.md 13, 5.3.5; P5-T10): two order instances and alpaca-mock run as separate
 * processes against PostgreSQL and Redis. The instance holding the trade updates connection (leader of
 * {@code order-trade-updates}) is killed (kill -9: its lock stays until the TTL ends) and the resting orders are filled
 * at once, while nobody listens to the trade updates: those updates are lost. Expected: the other instance becomes
 * leader within 30 seconds with a higher epoch, the open orders poll finds the fills, every order ends FILLED with its
 * whole quantity, one fill and one OrderFilled each; orders filled after the switch come through the new leader's
 * stream. No Kafka: the order events stay in the outbox table.
 */
@Testcontainers
class OrderLeaderFailoverIntegrationTest {

    static final Duration TAKEOVER_LIMIT = Duration.ofSeconds(30);
    static final Duration WAIT = Duration.ofSeconds(60);
    static final String ROLE = "order-trade-updates";
    static final Pattern LEADER_ACTIVE =
            Pattern.compile("^leader_active\\{[^}]*role=\"" + ROLE + "\"[^}]*} (\\S+)$", Pattern.MULTILINE);
    static final Pattern LEADER_EPOCH =
            Pattern.compile("^leader_epoch\\{[^}]*role=\"" + ROLE + "\"[^}]*} (\\S+)$", Pattern.MULTILINE);

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(
            DockerImageName.parse("timescale/timescaledb:2.32.1-pg18").asCompatibleSubstituteFor("postgres"));

    @Container
    static final RedisContainer REDIS = new RedisContainer(DockerImageName.parse("redis:8.8.4-alpine"));

    final List<ChildProcess> processes = new ArrayList<>();
    JdbcTemplate jdbc;

    @BeforeAll
    static void trustEvents() {
        EventClasses.trust();
    }

    @AfterEach
    void stopAll() {
        processes.reversed().forEach(ChildProcess::close);
    }

    /** alpaca-mock with its streams (trade updates) and no market data replay: only the books the test sets. */
    ChildProcess startMock(int streamPort) {
        int port = ChildProcess.freePort();
        ChildProcess mock = ChildProcess.start(
                "alpaca-mock",
                port,
                List.of("-jar", System.getProperty("alpaca-mock.jar")),
                List.of(
                        "--server.port=" + port,
                        "--mock.websocket-port=" + streamPort,
                        "--mock.replay.enabled=false",
                        "--spring.main.banner-mode=off"));
        processes.add(mock);
        mock.awaitHttp("/actuator/health", Duration.ofSeconds(60));
        return mock;
    }

    ChildProcess startInstance(String name, ChildProcess mock, int streamPort) {
        int port = ChildProcess.freePort();
        List<String> args = List.of(
                "--server.port=" + port,
                "--spring.profiles.active=mock",
                // No Nacos, no Vault (see no-nacos.properties): settings are passed here instead.
                "--spring.cloud.nacos.config.enabled=false",
                "--spring.cloud.nacos.discovery.enabled=false",
                "--spring.cloud.vault.enabled=false",
                "--spring.config.on-not-found=ignore",
                "--alpaca.key-id=test-key",
                "--alpaca.secret-key=test-secret",
                "--alpaca.trading-url=http://localhost:" + mock.port,
                "--alpaca.data-url=http://localhost:" + mock.port,
                "--alpaca.market-data-stream-url=ws://localhost:1/v1beta3/crypto/us",
                "--alpaca.trade-updates-stream-url=ws://localhost:" + streamPort + "/stream",
                "--spring.datasource.url=" + POSTGRES.getJdbcUrl(),
                "--spring.datasource.username=" + POSTGRES.getUsername(),
                "--spring.datasource.password=" + POSTGRES.getPassword(),
                "--spring.flyway.create-schemas=true",
                "--spring.data.redis.host=" + REDIS.getHost(),
                "--spring.data.redis.port=" + REDIS.getFirstMappedPort(),
                // Events stay in the outbox table; nothing reaches Kafka, risk or ledger (orders are inserted as
                // FUNDS_FROZEN, the state after risk and the freeze).
                "--crypto-trading.outbox.enabled=false",
                "--spring.kafka.bootstrap-servers=localhost:1",
                "--apicurio.registry.url=http://localhost:1/apis/registry/v3",
                "--spring.grpc.client.channel.risk.target=static://127.0.0.1:1",
                "--crypto-trading.internal-client.client-secret=unused",
                "--crypto-trading.internal-client.token-uri=http://localhost:1/token",
                "--crypto-trading.internal-client.urls.ledger=http://localhost:1",
                "--order.submit.poll-interval=100ms",
                // Fast poll; an order is polled once nothing changed it for 5 s, so live updates win after the switch.
                "--order.recovery.poll-interval=2s",
                "--order.recovery.poll-quiet=5s",
                "--spring.main.banner-mode=off");
        ChildProcess instance = ChildProcess.start(
                name,
                port,
                List.of(
                        "-cp",
                        System.getProperty("failover.service-classpath"),
                        "com.cryptotrading.order.OrderApplication"),
                args);
        processes.add(instance);
        instance.awaitHttp("/actuator/prometheus", Duration.ofMinutes(2));
        return instance;
    }

    static boolean isLeader(ChildProcess instance) {
        return instance.get("/actuator/prometheus")
                .map(LEADER_ACTIVE::matcher)
                .filter(Matcher::find)
                .map(matcher -> Double.parseDouble(matcher.group(1)) == 1.0)
                .orElse(false);
    }

    static long epoch(ChildProcess instance) {
        return instance.get("/actuator/prometheus")
                .map(LEADER_EPOCH::matcher)
                .filter(Matcher::find)
                .map(matcher -> (long) Double.parseDouble(matcher.group(1)))
                .orElse(0L);
    }

    static void post(ChildProcess mock, String path, String json) {
        try {
            HttpResponse<String> response = ChildProcess.HTTP.send(
                    HttpRequest.newBuilder(URI.create(mock.url(path)))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(json))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertThat(response.statusCode()).as(response.body()).isLessThan(300);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    /** The BTC/USD book: a limit buy at 40,000 rests while the best ask is above it and fills once it is below. */
    static void bestAsk(ChildProcess mock, String price) {
        post(mock, "/admin/orderbooks", """
                {"symbol":"BTC/USD","bids":[{"p":19000,"s":1}],"asks":[{"p":%s,"s":1}]}
                """.formatted(price));
    }

    /** A limit buy of 0.001 BTC at 40,000 that passed risk and the freeze, queued for submission. */
    long frozenOrder(String userId) {
        long id = jdbc.queryForObject("SELECT nextval(pg_get_serial_sequence('\"order\".orders', 'id'))", Long.class);
        jdbc.update("""
                INSERT INTO "order".orders (id, client_order_id, user_id, symbol, source, type, side, tif, qty,
                    limit_price, status, filled_qty, created_at, created_by, updated_at, updated_by, version)
                OVERRIDING SYSTEM VALUE
                VALUES (?, ?, ?, 'BTC/USD', 'MANUAL', 'LIMIT', 'BUY', 'GTC', 0.001, 40000, 'FUNDS_FROZEN', 0,
                    now(), ?, now(), ?, 0)
                """, id, "ct-" + id, userId, userId, userId);
        jdbc.update("INSERT INTO \"order\".submit_outbox (order_id) VALUES (?)", id);
        return id;
    }

    String status(long id) {
        return jdbc.queryForObject("SELECT status FROM \"order\".orders WHERE id = ?", String.class, id);
    }

    List<String> executions(long id) {
        return jdbc.queryForList(
                "SELECT execution_id FROM \"order\".order_fill WHERE order_id = ? ORDER BY id", String.class, id);
    }

    List<OrderEvent> filledEvents(long id) {
        return jdbc
                .query("SELECT payload FROM \"order\".outbox WHERE topic = 'order.events' ORDER BY id", (rs, row) -> {
                    try {
                        return OrderEvent.getDecoder().decode(rs.getBytes("payload"));
                    } catch (IOException e) {
                        throw new UncheckedIOException(e);
                    }
                })
                .stream()
                .filter(event ->
                        event.getOrderId() == id && event.getEventType().equals("OrderFilled"))
                .toList();
    }

    void assertFilledOnce(long id) {
        assertThat(status(id)).isEqualTo("FILLED");
        assertThat(jdbc.queryForObject("SELECT filled_qty FROM \"order\".orders WHERE id = ?", BigDecimal.class, id))
                .isEqualByComparingTo("0.001");
        assertThat(executions(id)).hasSize(1);
        assertThat(filledEvents(id)).singleElement().satisfies(event -> {
            assertThat(event.getStatus()).isEqualTo("FILLED");
            assertThat(event.getFillQty()).isEqualByComparingTo("0.001");
            assertThat(event.getFilledQty()).isEqualByComparingTo("0.001");
        });
    }

    @Test
    void killedLeaderIsReplacedAndFillsDuringTheSwitchAreRecovered() {
        int streamPort = ChildProcess.freePort();
        ChildProcess mock = startMock(streamPort);
        bestAsk(mock, "50000");
        ChildProcess a = startInstance("order-a", mock, streamPort);
        jdbc = new JdbcTemplate(
                new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword()));
        await().atMost(TAKEOVER_LIMIT).until(() -> isLeader(a));
        long epochA = epoch(a);
        ChildProcess b = startInstance("order-b", mock, streamPort);
        assertThat(isLeader(b)).isFalse();

        // Resting orders, submitted by whichever instance claims them.
        List<Long> beforeSwitch = List.of(frozenOrder("alice"), frozenOrder("bob"), frozenOrder("alice"));
        await().atMost(WAIT)
                .until(() -> beforeSwitch.stream().allMatch(id -> status(id).equals("ACCEPTED")));

        Instant killed = Instant.now();
        a.kill();
        // Filled at Alpaca while no instance holds the trade updates stream.
        bestAsk(mock, "39000");
        await().atMost(TAKEOVER_LIMIT).pollInterval(Duration.ofMillis(200)).until(() -> isLeader(b));
        Duration takeover = Duration.between(killed, Instant.now());
        long epochB = epoch(b);
        System.out.printf("FAILOVER takeover %d ms, epoch %d -> %d%n", takeover.toMillis(), epochA, epochB);
        assertThat(takeover).isLessThan(TAKEOVER_LIMIT);
        assertThat(epochB).isGreaterThan(epochA);

        await().atMost(WAIT)
                .until(() -> beforeSwitch.stream().allMatch(id -> status(id).equals("FILLED")));
        assertThat(beforeSwitch).allSatisfy(id -> {
            assertFilledOnce(id);
            assertThat(executions(id).getFirst()).as("recorded by the poll").startsWith("recovered-");
        });

        // After the switch: the new leader's stream reports fills as they happen.
        bestAsk(mock, "50000");
        List<Long> afterSwitch = List.of(frozenOrder("alice"), frozenOrder("carol"));
        await().atMost(WAIT)
                .until(() -> afterSwitch.stream().allMatch(id -> status(id).equals("ACCEPTED")));
        bestAsk(mock, "39000");
        await().atMost(Duration.ofSeconds(4))
                .until(() -> afterSwitch.stream().allMatch(id -> status(id).equals("FILLED")));
        assertThat(afterSwitch).allSatisfy(id -> {
            assertFilledOnce(id);
            assertThat(executions(id).getFirst()).as("from the trade updates").doesNotStartWith("recovered-");
        });
        assertThat(jdbc.queryForObject(
                        "SELECT count(*) FROM \"order\".orders WHERE status NOT IN ('FILLED')", Integer.class))
                .isZero();
    }
}
