package com.cryptotrading.strategy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;

import com.cryptotrading.events.EventClasses;
import com.cryptotrading.events.audit.AuditEvent;
import com.cryptotrading.events.order.OrderEvent;
import com.cryptotrading.events.strategy.StrategySignal;
import com.cryptotrading.strategy.model.dto.RunningInstance;
import com.cryptotrading.strategy.model.dto.SignalDraft;
import com.cryptotrading.strategy.model.enums.StrategyType;
import com.cryptotrading.strategy.service.SignalExecutionService;
import com.cryptotrading.strategy.service.SignalService;
import com.cryptotrading.strategy.strategy.SignalIds;
import com.redis.testcontainers.RedisContainer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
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
import tools.jackson.databind.json.JsonMapper;

/**
 * Strategy management (P7-T04) over HTTP against PostgreSQL (strategy_def from Flyway, audit_outbox) and Redis
 * (md:assets as market-data writes it): parameter checks of the three types, the lifecycle, the running limit and
 * the STRATEGY_* audit records. Bearer token {@code <sub>}.
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"strategy.max-running-per-user=5", "strategy.dca.intervals=1h,1d"})
@Testcontainers
@TestPropertySource(locations = "classpath:no-nacos.properties")
class StrategyIntegrationTest {

    static final String ALICE = "a11ce000-0000-4000-8000-000000000002";
    static final String BOB = "b0b00000-0000-4000-8000-000000000003";
    static final ParameterizedTypeReference<Map<String, Object>> BODY = new ParameterizedTypeReference<>() {};
    static final ParameterizedTypeReference<List<Map<String, Object>>> LIST = new ParameterizedTypeReference<>() {};
    static final JsonMapper JSON = JsonMapper.builder().build();

    static final Map<String, Object> MA = Map.of("timeframe", "5m", "fastPeriod", 5, "slowPeriod", 20, "amount", "25");
    static final Map<String, Object> GRID =
            Map.of("lowerPrice", "90000", "upperPrice", "100000", "gridCount", 10, "qtyPerGrid", "0.0002");
    static final Map<String, Object> DCA = Map.of("interval", "1d", "amount", "15");

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = PostgresContainer.create();

    @Container
    @ServiceConnection
    static final RedisContainer REDIS = new RedisContainer(DockerImageName.parse("redis:8.8.4-alpine"));

    @LocalServerPort
    int port;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    StringRedisTemplate redis;

    @Autowired
    SignalService signals;

    @Autowired
    SignalExecutionService executor;

    static final ExecutorStandIn STAND_IN = newStandIn();

    static ExecutorStandIn newStandIn() {
        try {
            return new ExecutorStandIn();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @DynamicPropertySource
    static void standIn(DynamicPropertyRegistry registry) {
        registry.add("crypto-trading.internal-client.token-uri", () -> STAND_IN.url() + "/token");
        registry.add("crypto-trading.internal-client.urls.order", STAND_IN::url);
        registry.add("crypto-trading.internal-client.urls.ledger", STAND_IN::url);
    }

    @MockitoBean
    JwtDecoder jwtDecoder;

    RestClient client;

    @BeforeAll
    static void trust() {
        EventClasses.trust();
    }

    @BeforeEach
    void setUp() {
        jdbc.execute("TRUNCATE audit_outbox, outbox, signal, strategy_instance");
        STAND_IN.clear();
        redis.delete("md:assets");
        redis.opsForHash()
                .putAll(
                        "md:assets",
                        Map.of(
                                "BTC/USD",
                                "{\"symbol\":\"BTC/USD\",\"status\":\"ACTIVE\",\"minOrderSize\":\"0.0001\","
                                        + "\"qtyIncrement\":\"0.000001\",\"priceIncrement\":\"0.01\","
                                        + "\"minOrderNotional\":\"10\"}",
                                "ETH/USD",
                                "{\"symbol\":\"ETH/USD\",\"status\":\"ACTIVE\",\"minOrderSize\":\"0.001\","
                                        + "\"qtyIncrement\":\"0.001\",\"priceIncrement\":\"0.1\","
                                        + "\"minOrderNotional\":null}",
                                "OLD/USD",
                                "{\"symbol\":\"OLD/USD\",\"status\":\"INACTIVE\",\"minOrderSize\":\"1\","
                                        + "\"qtyIncrement\":\"1\",\"priceIncrement\":\"0.01\"}"));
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
                    .claim("preferred_username", subject.substring(0, 5))
                    .claim("realm_access", Map.of("roles", List.of("user")))
                    .claim("scope", subject.startsWith("svc-") ? "internal.strategy" : "")
                    .issuedAt(Instant.now())
                    .expiresAt(Instant.now().plusSeconds(300))
                    .build();
        });
    }

    ResponseEntity<Map<String, Object>> call(HttpMethod method, String user, String path, Object body) {
        return client.method(method)
                .uri(path)
                .header("Authorization", "Bearer " + user)
                .contentType(MediaType.APPLICATION_JSON)
                .body(JSON.writeValueAsString(body))
                .retrieve()
                .toEntity(BODY);
    }

    ResponseEntity<Map<String, Object>> call(HttpMethod method, String user, String path) {
        return client.method(method)
                .uri(path)
                .header("Authorization", "Bearer " + user)
                .retrieve()
                .toEntity(BODY);
    }

    ResponseEntity<Map<String, Object>> create(String user, String type, String symbol, Map<String, Object> params) {
        return call(HttpMethod.POST, user, "/api/strategies", Map.of("type", type, "symbol", symbol, "params", params));
    }

    long createdId(String user, String type, Map<String, Object> params) {
        ResponseEntity<Map<String, Object>> created = create(user, type, "BTC/USD", params);
        assertThat(created.getStatusCode().value()).as("%s", created.getBody()).isEqualTo(201);
        return ((Number) created.getBody().get("id")).longValue();
    }

    /** The {@code errors} of a 400 INVALID_STRATEGY_PARAMS as "field:rule". */
    @SuppressWarnings("unchecked") // Problem Details field from JSON
    List<String> violations(String type, String symbol, Map<String, Object> params) {
        ResponseEntity<Map<String, Object>> response = create(ALICE, type, symbol, params);
        assertThat(response.getStatusCode().value()).isEqualTo(400);
        assertThat(response.getBody()).containsEntry("code", "INVALID_STRATEGY_PARAMS");
        return ((List<Map<String, String>>) response.getBody().get("errors"))
                .stream()
                        .map(error -> error.get("field") + ":" + error.get("rule"))
                        .toList();
    }

    static Map<String, Object> with(Map<String, Object> params, String key, Object value) {
        Map<String, Object> changed = new java.util.HashMap<>(params);
        changed.put(key, value);
        return changed;
    }

    static Map<String, Object> without(Map<String, Object> params, String key) {
        Map<String, Object> changed = new java.util.HashMap<>(params);
        changed.remove(key);
        return changed;
    }

    @Test
    void theTypesComeWithTheirSchemasAndTheAllowedDcaIntervals() {
        List<Map<String, Object>> types = client.get()
                .uri("/api/strategies/types")
                .header("Authorization", "Bearer " + ALICE)
                .retrieve()
                .body(LIST);

        assertThat(types).extracting(type -> type.get("type")).containsExactly("MA_CROSS", "GRID", "DCA");
        String dca = JSON.writeValueAsString(types.getLast().get("paramsSchema"));
        assertThat(dca).contains("\"enum\":[\"1h\",\"1d\"]").contains("\"required\":[\"interval\",\"amount\"]");
    }

    @Test
    void movingAverageParametersAreChecked() {
        assertThat(violations("MA_CROSS", "BTC/USD", without(MA, "amount"))).containsExactly("amount:required");
        assertThat(violations("MA_CROSS", "BTC/USD", with(MA, "timeframe", "2m")))
                .containsExactly("timeframe:enum");
        assertThat(violations("MA_CROSS", "BTC/USD", with(MA, "fastPeriod", 1))).containsExactly("fastPeriod:minimum");
        assertThat(violations("MA_CROSS", "BTC/USD", with(MA, "slowPeriod", "20")))
                .containsExactly("slowPeriod:type");
        assertThat(violations("MA_CROSS", "BTC/USD", with(MA, "extra", 1)))
                .containsExactly("extra:additionalProperties");
        assertThat(violations("MA_CROSS", "BTC/USD", with(MA, "amount", "1e3"))).containsExactly("amount:pattern");
        // Rules checked in code once the schema passes.
        assertThat(violations("MA_CROSS", "BTC/USD", with(MA, "fastPeriod", 20)))
                .containsExactly("slowPeriod:greaterThanFast");
        assertThat(violations("MA_CROSS", "BTC/USD", with(MA, "amount", "9.99")))
                .containsExactly("amount:minNotional");
        assertThat(violations("MA_CROSS", "BTC/USD", with(MA, "amount", "200000.01")))
                .containsExactly("amount:maxNotional");

        assertThat(create(ALICE, "MA_CROSS", "BTC/USD", MA).getStatusCode().value())
                .isEqualTo(201);
    }

    @Test
    void gridParametersAreChecked() {
        assertThat(violations("GRID", "BTC/USD", with(GRID, "gridCount", 51))).containsExactly("gridCount:maximum");
        assertThat(violations("GRID", "BTC/USD", with(GRID, "upperPrice", "90000")))
                .containsExactly("upperPrice:greaterThanLower");
        assertThat(violations("GRID", "BTC/USD", with(GRID, "lowerPrice", "90000.001")))
                .containsExactly("lowerPrice:priceIncrement");
        assertThat(violations("GRID", "BTC/USD", with(GRID, "qtyPerGrid", "0.00005")))
                .containsExactly("qtyPerGrid:minOrderSize");
        assertThat(violations("GRID", "BTC/USD", with(GRID, "qtyPerGrid", "0.0002005")))
                .containsExactly("qtyPerGrid:qtyIncrement");
        // 0.0001 at 90,000 is 9 USD: below the pair's minimum order value.
        assertThat(violations("GRID", "BTC/USD", with(GRID, "qtyPerGrid", "0.0001")))
                .containsExactly("qtyPerGrid:minNotional");
        assertThat(violations("GRID", "BTC/USD", with(with(GRID, "upperPrice", "90000.10"), "gridCount", 11)))
                .containsExactly("gridCount:stepTooSmall");

        assertThat(create(ALICE, "GRID", "BTC/USD", GRID).getStatusCode().value())
                .isEqualTo(201);
    }

    @Test
    void dcaParametersAreChecked() {
        assertThat(violations("DCA", "BTC/USD", with(DCA, "interval", "1m"))).containsExactly("interval:enum");
        // 1w is in the schema but not among the intervals strategy.yaml allows here.
        assertThat(violations("DCA", "BTC/USD", with(DCA, "interval", "1w"))).containsExactly("interval:notAllowed");
        // ETH/USD has no minimum order value of its own: 10 USD.
        assertThat(violations("DCA", "ETH/USD", with(DCA, "amount", "9"))).containsExactly("amount:minNotional");

        assertThat(create(ALICE, "DCA", "ETH/USD", DCA).getStatusCode().value()).isEqualTo(201);
    }

    @Test
    void onlyActivePairsAreAccepted() {
        assertThat(create(ALICE, "DCA", "OLD/USD", DCA).getBody()).containsEntry("code", "SYMBOL_NOT_TRADABLE");
        assertThat(create(ALICE, "DCA", "XYZ/USD", DCA).getBody()).containsEntry("code", "SYMBOL_NOT_TRADABLE");
        assertThat(call(
                                HttpMethod.POST,
                                ALICE,
                                "/api/strategies",
                                Map.of("type", "NOPE", "symbol", "BTC/USD", "params", DCA))
                        .getStatusCode()
                        .value())
                .isEqualTo(400);
    }

    @Test
    void anInstanceIsCreatedPausedChangedOnlyWhilePausedAndDeletedWithItsHistoryKept() {
        long id = createdId(ALICE, "MA_CROSS", MA);
        String path = "/api/strategies/" + id;

        Map<String, Object> created = call(HttpMethod.GET, ALICE, path).getBody();
        assertThat(created).containsEntry("status", "PAUSED").containsEntry("symbol", "BTC/USD");
        assertThat(created.get("params")).isEqualTo(MA);

        Map<String, Object> changed = with(MA, "amount", "30");
        assertThat(call(HttpMethod.PUT, ALICE, path, Map.of("symbol", "ETH/USD", "params", changed))
                        .getBody())
                .containsEntry("symbol", "ETH/USD")
                .containsEntry("params", changed);

        assertThat(call(HttpMethod.POST, ALICE, path + "/start").getBody()).containsEntry("status", "RUNNING");
        assertThat(call(HttpMethod.POST, ALICE, path + "/start").getBody()).containsEntry("status", "RUNNING");
        assertThat(call(HttpMethod.PUT, ALICE, path, Map.of("symbol", "BTC/USD", "params", MA))
                        .getBody())
                .containsEntry("code", "STRATEGY_RUNNING");
        assertThat(call(HttpMethod.DELETE, ALICE, path).getBody()).containsEntry("code", "STRATEGY_RUNNING");
        assertThat(call(HttpMethod.POST, ALICE, path + "/pause").getBody()).containsEntry("status", "PAUSED");
        assertThat(call(HttpMethod.DELETE, ALICE, path).getStatusCode().value()).isEqualTo(204);

        assertThat(call(HttpMethod.GET, ALICE, path).getBody()).containsEntry("code", "STRATEGY_NOT_FOUND");
        assertThat(client.get()
                        .uri("/api/strategies")
                        .header("Authorization", "Bearer " + ALICE)
                        .retrieve()
                        .body(LIST))
                .isEmpty();
        assertThat(jdbc.queryForObject("SELECT status FROM strategy_instance WHERE id = ?", String.class, id))
                .isEqualTo("DELETED");

        List<AuditEvent> records = AuditRecords.of(jdbc, "STRATEGY", String.valueOf(id));
        assertThat(records)
                .extracting(r -> r.getAction() + ":" + r.getResult() + ":" + r.getErrorCode())
                .containsExactly(
                        "STRATEGY_CREATE:SUCCESS:null",
                        "STRATEGY_UPDATE:SUCCESS:null",
                        "STRATEGY_START:SUCCESS:null",
                        "STRATEGY_START:SUCCESS:null",
                        "STRATEGY_UPDATE:FAILURE:STRATEGY_RUNNING",
                        "STRATEGY_DELETE:FAILURE:STRATEGY_RUNNING",
                        "STRATEGY_PAUSE:SUCCESS:null",
                        "STRATEGY_DELETE:SUCCESS:null");
        assertThat(records).allSatisfy(r -> assertThat(r.getActorId()).isEqualTo(ALICE));
        AuditEvent update = records.get(1);
        assertThat(update.getBefore()).contains("\"symbol\":\"BTC/USD\"").contains("\"amount\":\"25\"");
        assertThat(update.getAfter()).contains("\"symbol\":\"ETH/USD\"").contains("\"amount\":\"30\"");
        assertThat(records.getLast().getAfter()).contains("\"status\":\"DELETED\"");
    }

    @Test
    void otherUsersInstancesAreNotFoundAndLeaveNoRecord() {
        long id = createdId(ALICE, "DCA", DCA);
        String path = "/api/strategies/" + id;

        assertThat(call(HttpMethod.GET, BOB, path).getStatusCode().value()).isEqualTo(404);
        assertThat(call(HttpMethod.POST, BOB, path + "/start").getBody()).containsEntry("code", "STRATEGY_NOT_FOUND");
        assertThat(call(HttpMethod.DELETE, BOB, path).getStatusCode().value()).isEqualTo(404);
        assertThat(call(HttpMethod.GET, BOB, path + "/signals").getStatusCode().value())
                .isEqualTo(404);

        assertThat(AuditRecords.of(jdbc, "STRATEGY", String.valueOf(id)))
                .extracting(AuditEvent::getAction)
                .containsExactly("STRATEGY_CREATE");
        assertThat(call(HttpMethod.GET, ALICE, path).getBody()).containsEntry("status", "PAUSED");
    }

    @Test
    void theSixthStartIsRejectedUntilAnotherInstanceIsPaused() {
        List<Long> ids = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            ids.add(createdId(ALICE, "DCA", DCA));
        }
        for (long id : ids.subList(0, 5)) {
            assertThat(call(HttpMethod.POST, ALICE, "/api/strategies/" + id + "/start")
                            .getBody())
                    .containsEntry("status", "RUNNING");
        }
        // Another user's instances do not count.
        long bobs = createdId(BOB, "DCA", DCA);
        assertThat(call(HttpMethod.POST, BOB, "/api/strategies/" + bobs + "/start")
                        .getBody())
                .containsEntry("status", "RUNNING");

        long sixth = ids.get(5);
        ResponseEntity<Map<String, Object>> rejected =
                call(HttpMethod.POST, ALICE, "/api/strategies/" + sixth + "/start");
        assertThat(rejected.getStatusCode().value()).isEqualTo(409);
        assertThat(rejected.getBody())
                .containsEntry("code", "STRATEGY_LIMIT_REACHED")
                .containsEntry("limit", 5);
        assertThat(AuditRecords.of(jdbc, "STRATEGY", String.valueOf(sixth)))
                .extracting(r -> r.getAction() + ":" + r.getResult() + ":" + r.getErrorCode())
                .containsExactly("STRATEGY_CREATE:SUCCESS:null", "STRATEGY_START:FAILURE:STRATEGY_LIMIT_REACHED");

        call(HttpMethod.POST, ALICE, "/api/strategies/" + ids.getFirst() + "/pause");
        assertThat(call(HttpMethod.POST, ALICE, "/api/strategies/" + sixth + "/start")
                        .getBody())
                .containsEntry("status", "RUNNING");
    }

    @Test
    void concurrentStartsCannotPassTheLimit() throws Exception {
        List<Long> ids = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            ids.add(createdId(ALICE, "DCA", DCA));
        }
        List<Callable<Integer>> starts = ids.stream()
                .<Callable<Integer>>map(id -> () -> call(HttpMethod.POST, ALICE, "/api/strategies/" + id + "/start")
                        .getStatusCode()
                        .value())
                .toList();
        List<Integer> statuses = new ArrayList<>();
        try (ExecutorService executor = Executors.newFixedThreadPool(ids.size())) {
            for (Future<Integer> result : executor.invokeAll(starts)) {
                statuses.add(result.get());
            }
        }

        assertThat(statuses).filteredOn(status -> status == 200).hasSize(5);
        assertThat(statuses).filteredOn(status -> status == 409).hasSize(3);
        assertThat(jdbc.queryForObject(
                        "SELECT count(*) FROM strategy_instance WHERE user_id = ? AND status = 'RUNNING'",
                        Integer.class,
                        ALICE))
                .isEqualTo(5);
    }

    @Test
    @SuppressWarnings("unchecked") // JSON body
    void signalsAreListedNewestFirstAndCounted() {
        long id = createdId(ALICE, "DCA", DCA);
        for (int i = 1; i <= 3; i++) {
            jdbc.update(
                    "INSERT INTO signal (id, instance_id, user_id, symbol, action, side, order_type, notional,"
                            + " triggered_at, created_at, created_by, updated_at, updated_by)"
                            + " VALUES (?, ?, ?, 'BTC/USD', 'BUY', 'BUY', 'MARKET', 15, ?, now(), 'test', now(), 'test')",
                    id + "-" + i,
                    id,
                    ALICE,
                    java.sql.Timestamp.from(Instant.parse("2026-12-09T0" + i + ":00:00Z")));
        }

        Map<String, Object> page = call(HttpMethod.GET, ALICE, "/api/strategies/" + id + "/signals?size=2")
                .getBody();
        assertThat(page).containsEntry("total", 3).containsEntry("page", 1).containsEntry("size", 2);
        assertThat((List<Map<String, Object>>) page.get("items"))
                .extracting(item -> item.get("id"))
                .containsExactly(id + "-3", id + "-2");
        assertThat(client.get()
                        .uri("/api/strategies")
                        .header("Authorization", "Bearer " + ALICE)
                        .retrieve()
                        .body(LIST))
                .singleElement()
                .satisfies(view -> assertThat(view).containsEntry("signalCount", 3));
        assertThat(call(HttpMethod.GET, ALICE, "/api/strategies/" + id).getBody())
                .containsEntry("signalCount", 3);
    }

    /** P7-T06: a signal decided again (replay, takeover) is stored once, under its deterministic id. */
    @Test
    void aSignalIsRecordedOncePerId() {
        long id = createdId(ALICE, "DCA", DCA);
        RunningInstance instance = new RunningInstance(id, ALICE, StrategyType.DCA, "BTC/USD", "{}", 0, Instant.EPOCH);
        Instant at = Instant.parse("2026-12-09T10:05:00Z");
        SignalDraft draft = new SignalDraft(
                "BUY", "BUY", "MARKET", null, new BigDecimal("25"), null, "fast average crossed above slow", at);
        String signalId = SignalIds.of(id, at, "BUY");

        assertThat(signals.record(instance, signalId, draft)).isTrue();
        assertThat(signals.record(instance, signalId, draft)).isFalse();

        assertThat(jdbc.queryForMap(
                        "SELECT instance_id, user_id, action, side, order_type, notional, created_by FROM signal"
                                + " WHERE id = ?",
                        signalId))
                .containsEntry("instance_id", id)
                .containsEntry("user_id", ALICE)
                .containsEntry("action", "BUY")
                .containsEntry("order_type", "MARKET")
                .satisfies(row -> assertThat((BigDecimal) row.get("notional")).isEqualByComparingTo("25"));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM signal", Integer.class))
                .isEqualTo(1);
        // P7-T09: its strategy.signals message, written once with the row.
        assertThat(outboxSignals()).singleElement().satisfies(event -> {
            assertThat(event.getSignalId()).isEqualTo(signalId);
            assertThat(event.getInstanceId()).isEqualTo(id);
            assertThat(event.getStrategyType()).isEqualTo("DCA");
            assertThat(event.getUserId()).isEqualTo(ALICE);
            assertThat(event.getSide()).isEqualTo("BUY");
            assertThat(event.getNotional()).isEqualByComparingTo("25");
            assertThat(event.getTriggeredAt()).isEqualTo(at);
        });
        assertThat(jdbc.queryForObject("SELECT msg_key FROM outbox", String.class))
                .isEqualTo(Long.toString(id));
    }

    List<StrategySignal> outboxSignals() {
        return jdbc.query("SELECT payload FROM outbox WHERE topic = 'strategy.signals' ORDER BY id", (rs, row) -> {
            try {
                return StrategySignal.getDecoder().decode(rs.getBytes("payload"));
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        });
    }

    /** Inserts the signal row as the runner does and returns its message, as the executor receives it. */
    StrategySignal stored(long instanceId, String side, @Nullable String qty, @Nullable String notional) {
        RunningInstance instance =
                new RunningInstance(instanceId, ALICE, StrategyType.MA_CROSS, "BTC/USD", "{}", 0, Instant.EPOCH);
        Instant at = Instant.parse("2026-12-09T10:00:00Z");
        String id = SignalIds.of(instanceId, at, side);
        signals.record(
                instance,
                id,
                new SignalDraft(
                        side,
                        side,
                        "MARKET",
                        qty == null ? null : new BigDecimal(qty),
                        notional == null ? null : new BigDecimal(notional),
                        null,
                        "test",
                        at));
        return outboxSignals().stream()
                .filter(event -> event.getSignalId().equals(id))
                .findFirst()
                .orElseThrow();
    }

    Map<String, Object> signalRow(String id) {
        return jdbc.queryForMap("SELECT order_id, order_status FROM signal WHERE id = ?", id);
    }

    /** P7-T09: a signal delivered twice gets one order (the signal id is the key); the order is on the signal. */
    @Test
    void theExecutorPlacesOneOrderPerSignalAndFollowsItsStatus() {
        long id = running(createdId(ALICE, "MA_CROSS", MA));
        StrategySignal buy = stored(id, "BUY", null, "25");

        executor.execute(buy);
        executor.execute(buy);

        assertThat(STAND_IN.orders)
                .hasSize(2)
                .allSatisfy(body -> assertThat(body)
                        .contains(
                                "\"idempotencyKey\":\"" + buy.getSignalId() + "\"",
                                "\"source\":\"STRATEGY\"",
                                "\"userId\":\"" + ALICE + "\"",
                                "\"type\":\"MARKET\"",
                                "\"tif\":\"IOC\"",
                                "\"notional\":25"));
        assertThat(STAND_IN.orderIds).hasSize(1);
        long orderId = STAND_IN.orderIds.get(buy.getSignalId());
        assertThat(signalRow(buy.getSignalId()))
                .containsEntry("order_id", orderId)
                .containsEntry("order_status", "FUNDS_FROZEN");

        // order.events keeps the status current; a final status is not replaced by a late placement answer, and
        // events of other orders change nothing.
        executor.track(orderEvent(orderId, buy.getSignalId(), "FILLED"));
        executor.execute(buy);
        executor.track(orderEvent(orderId + 1, "0fa3e1b2-0000-4000-8000-000000000000", "CANCELED"));
        assertThat(signalRow(buy.getSignalId())).containsEntry("order_status", "FILLED");
    }

    @Test
    void aSellIsCappedAtTheAvailableCoinOrSkippedBelowTheMinimum() {
        long id = running(createdId(ALICE, "MA_CROSS", MA));
        // Bought 0.0025, the fee took 0.0000063 of it.
        STAND_IN.balances.put(ALICE, "[{\"asset\":\"BTC\",\"available\":\"0.0024937\",\"frozen\":\"0\"}]");
        StrategySignal sell = stored(id, "SELL", "0.0025", null);

        executor.execute(sell);

        // Rounded down to the pair's qtyIncrement 0.000001.
        assertThat(STAND_IN.orders).singleElement().asString().contains("\"qty\":0.002493", "\"side\":\"SELL\"");

        STAND_IN.clear();
        STAND_IN.balances.put(ALICE, "[{\"asset\":\"BTC\",\"available\":\"0.00005\",\"frozen\":\"0\"}]");
        long other = running(createdId(ALICE, "MA_CROSS", MA));
        StrategySignal tooSmall = stored(other, "SELL", "0.0025", null);
        executor.execute(tooSmall);
        assertThat(STAND_IN.orders).isEmpty();
        assertThat(signalRow(tooSmall.getSignalId())).containsEntry("order_status", "SKIPPED");
    }

    @Test
    void aRequestOrderRefusesIsNotSentAgain() {
        long id = running(createdId(ALICE, "MA_CROSS", MA));
        STAND_IN.orderStatus = 400;
        StrategySignal buy = stored(id, "BUY", null, "25");

        executor.execute(buy);

        assertThat(signalRow(buy.getSignalId())).containsEntry("order_status", "INVALID");
        assertThat(STAND_IN.orders).hasSize(1);
    }

    /** Marks the instance RUNNING (no runner: the runtime is off in these tests). */
    long running(long id) {
        jdbc.update("UPDATE strategy_instance SET status = 'RUNNING' WHERE id = ?", id);
        return id;
    }

    /** P7-T08: a signal decided just before a pause places no order. */
    @Test
    void aSignalOfAPausedInstancePlacesNoOrder() {
        long id = createdId(ALICE, "MA_CROSS", MA);
        StrategySignal buy = stored(id, "BUY", null, "25");

        executor.execute(buy);

        assertThat(STAND_IN.orders).isEmpty();
        assertThat(signalRow(buy.getSignalId())).containsEntry("order_status", "SKIPPED");
    }

    /** P7-T08: the open orders of paused instances are canceled until final; those of running ones are left. */
    @Test
    void theOrdersOfPausedInstancesAreCanceledUntilFinal() {
        long paused = running(createdId(ALICE, "MA_CROSS", MA));
        long active = running(createdId(ALICE, "MA_CROSS", MA));
        StrategySignal resting = stored(paused, "BUY", null, "25");
        StrategySignal done = stored(paused, "SELL", "0.001", null);
        StrategySignal kept = stored(active, "BUY", null, "25");
        STAND_IN.balances.put(ALICE, "[{\"asset\":\"BTC\",\"available\":\"1\",\"frozen\":\"0\"}]");
        for (StrategySignal signal : List.of(resting, done, kept)) {
            executor.execute(signal);
        }
        long restingOrder = STAND_IN.orderIds.get(resting.getSignalId());
        executor.track(orderEvent(STAND_IN.orderIds.get(done.getSignalId()), done.getSignalId(), "FILLED"));
        jdbc.update("UPDATE strategy_instance SET status = 'PAUSED' WHERE id = ?", paused);

        assertThat(executor.cancelOrdersOfInactiveInstances(100)).isEqualTo(1);
        assertThat(signalRow(resting.getSignalId())).containsEntry("order_status", "CANCEL_REQUESTED");
        STAND_IN.cancelAnswers.put(restingOrder, "CANCELED");
        assertThat(executor.cancelOrdersOfInactiveInstances(100)).isEqualTo(1);
        assertThat(executor.cancelOrdersOfInactiveInstances(100)).isZero();

        assertThat(STAND_IN.cancels).containsExactly(restingOrder, restingOrder);
        assertThat(signalRow(resting.getSignalId())).containsEntry("order_status", "CANCELED");
        assertThat(signalRow(kept.getSignalId())).containsEntry("order_status", "FUNDS_FROZEN");
    }

    static OrderEvent orderEvent(long orderId, String key, String status) {
        return OrderEvent.newBuilder()
                .setEventId(UUID.randomUUID())
                .setEventType("OrderFilled")
                .setOccurredAt(Instant.parse("2026-12-09T10:00:01Z"))
                .setProducer("order")
                .setOrderId(orderId)
                .setClientOrderId("ct-" + orderId)
                .setUserId(ALICE)
                .setSymbol("BTC/USD")
                .setSide("BUY")
                .setType("MARKET")
                .setTif("IOC")
                .setSource("STRATEGY")
                .setStatus(status)
                .setFilledQty(new BigDecimal("0.0025").setScale(18))
                .setIdempotencyKey(key)
                .build();
    }

    /** P7-T09: a reset pauses all running instances of the user, audited as the reset on behalf of the user. */
    @Test
    void pauseAllPausesTheUsersRunningInstances() {
        long first = createdId(ALICE, "DCA", DCA);
        long second = createdId(ALICE, "MA_CROSS", MA);
        createdId(ALICE, "DCA", DCA);
        long bobs = createdId(BOB, "DCA", DCA);
        for (long id : List.of(first, second)) {
            call(HttpMethod.POST, ALICE, "/api/strategies/" + id + "/start");
        }
        call(HttpMethod.POST, BOB, "/api/strategies/" + bobs + "/start");

        ResponseEntity<Map<String, Object>> response =
                call(HttpMethod.POST, "svc-account", "/internal/users/" + ALICE + "/pause-all");
        ResponseEntity<Map<String, Object>> again =
                call(HttpMethod.POST, "svc-account", "/internal/users/" + ALICE + "/pause-all");

        assertThat(response.getBody()).containsEntry("paused", 2);
        assertThat(again.getBody()).containsEntry("paused", 0);
        assertThat(jdbc.queryForList("SELECT status FROM strategy_instance ORDER BY id", String.class))
                .containsExactly("PAUSED", "PAUSED", "PAUSED", "RUNNING");
        assertThat(AuditRecords.of(jdbc, "STRATEGY", String.valueOf(second)))
                .last()
                .satisfies(event -> {
                    assertThat(event.getAction()).isEqualTo("STRATEGY_PAUSE");
                    assertThat(event.getActorId()).isEqualTo("system:account-reset");
                    assertThat(event.getOnBehalfOf()).isEqualTo(ALICE);
                });
        // Users cannot call it (no internal scope).
        assertThat(call(HttpMethod.POST, ALICE, "/internal/users/" + ALICE + "/pause-all")
                        .getStatusCode()
                        .value())
                .isEqualTo(403);
    }

    /** P7-T07: starting checks the parameters again, against the pair's current minimum order value. */
    @Test
    @SuppressWarnings("unchecked") // JSON body
    void startRejectsAnAmountBelowARaisedMinimum() {
        long id = createdId(ALICE, "DCA", DCA);
        redis.opsForHash()
                .put(
                        "md:assets",
                        "BTC/USD",
                        "{\"symbol\":\"BTC/USD\",\"status\":\"ACTIVE\",\"minOrderSize\":\"0.0001\","
                                + "\"qtyIncrement\":\"0.000001\",\"priceIncrement\":\"0.01\","
                                + "\"minOrderNotional\":\"20\"}");

        ResponseEntity<Map<String, Object>> refused = call(HttpMethod.POST, ALICE, "/api/strategies/" + id + "/start");

        assertThat(refused.getStatusCode().value()).isEqualTo(400);
        assertThat(refused.getBody()).containsEntry("code", "INVALID_STRATEGY_PARAMS");
        assertThat((List<Map<String, Object>>) refused.getBody().get("errors"))
                .singleElement()
                .satisfies(error ->
                        assertThat(error).containsEntry("field", "amount").containsEntry("rule", "minNotional"));
        assertThat(jdbc.queryForObject("SELECT status FROM strategy_instance WHERE id = ?", String.class, id))
                .isEqualTo("PAUSED");
    }
}
