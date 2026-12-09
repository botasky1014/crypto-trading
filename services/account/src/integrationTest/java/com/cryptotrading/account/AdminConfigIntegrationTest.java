package com.cryptotrading.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;

import com.cryptotrading.events.EventClasses;
import com.cryptotrading.events.audit.AuditEvent;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeAll;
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
import tools.jackson.databind.json.JsonMapper;

/**
 * The admin config API (P6-T05) over HTTP against PostgreSQL (audit_outbox) and a stand-in for Nacos: whitelist,
 * YAML check, the md5 guard against concurrent edits, and the CONFIG_UPDATE records. Bearer token {@code <sub>};
 * a sub starting with {@code admin} has the realm role admin.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Testcontainers
@TestPropertySource(locations = "classpath:no-nacos.properties")
class AdminConfigIntegrationTest {

    static final String ADMIN = "admin-0000-4000-8000-000000000001";
    static final String ALICE = "a11ce000-0000-4000-8000-000000000002";
    static final String RISK = "risk:\n  max-orders-per-minute: 30\n";
    static final ParameterizedTypeReference<Map<String, Object>> BODY = new ParameterizedTypeReference<>() {};
    static final JsonMapper JSON = JsonMapper.builder().build();

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = PostgresContainer.create();

    @DynamicPropertySource
    static void stubs(DynamicPropertyRegistry registry) {
        LedgerStub.register(registry);
        NacosStub.register(registry);
    }

    @LocalServerPort
    int port;

    @Autowired
    JdbcTemplate jdbc;

    @MockitoBean
    JwtDecoder jwtDecoder;

    RestClient client;

    @BeforeAll
    static void trust() {
        EventClasses.trust();
    }

    @BeforeEach
    void setUp() {
        jdbc.execute("TRUNCATE audit_outbox");
        NacosStub.reset();
        NacosStub.CONFIGS.put("risk.yaml", RISK);
        NacosStub.CONFIGS.put("common.yaml", "spring:\n  kafka: {}\n");
        // JDK client: Apache HttpClient 5 (the default when present) would retry a PUT answered with 503.
        client = RestClient.builder()
                .requestFactory(new JdkClientHttpRequestFactory())
                .baseUrl("http://localhost:" + port)
                .defaultStatusHandler(HttpStatusCode::isError, (request, response) -> {})
                .build();
        given(jwtDecoder.decode(anyString())).willAnswer(call -> {
            String subject = call.getArgument(0);
            List<String> roles = subject.startsWith("admin") ? List.of("admin", "user") : List.of("user");
            return Jwt.withTokenValue(subject)
                    .header("alg", "none")
                    .subject(subject)
                    .claim("preferred_username", subject.substring(0, 5))
                    .claim("realm_access", Map.of("roles", roles))
                    .issuedAt(Instant.now())
                    .expiresAt(Instant.now().plusSeconds(300))
                    .build();
        });
    }

    ResponseEntity<Map<String, Object>> get(String user, String path) {
        return client.get()
                .uri(path)
                .header("Authorization", "Bearer " + user)
                .retrieve()
                .toEntity(BODY);
    }

    ResponseEntity<Map<String, Object>> put(String user, String dataId, Map<String, Object> body) {
        return client.put()
                .uri("/api/admin/configs/{dataId}", dataId)
                .header("Authorization", "Bearer " + user)
                .contentType(MediaType.APPLICATION_JSON)
                .body(JSON.writeValueAsString(body))
                .retrieve()
                .toEntity(BODY);
    }

    static Map<String, Object> update(String content, String reason, String md5) {
        return md5 == null
                ? Map.of("content", content, "reason", reason)
                : Map.of("content", content, "reason", reason, "md5", md5);
    }

    static Object field(ResponseEntity<Map<String, Object>> response, String name) {
        return java.util.Objects.requireNonNull(response.getBody()).get(name);
    }

    @Test
    void theListShowsTheManagedConfigsOnly() {
        ResponseEntity<List<Map<String, Object>>> list = client.get()
                .uri("/api/admin/configs")
                .header("Authorization", "Bearer " + ADMIN)
                .retrieve()
                .toEntity(new ParameterizedTypeReference<>() {});

        assertThat(list.getStatusCode().value()).isEqualTo(200);
        assertThat(list.getBody())
                .extracting(c -> c.get("dataId") + ":" + c.get("exists"))
                .containsExactly(
                        "risk.yaml:true",
                        "order.yaml:false",
                        "ledger.yaml:false",
                        "account.yaml:false",
                        "strategy.yaml:false",
                        "market-data.yaml:false");
        assertThat(get(ADMIN, "/api/admin/configs/risk.yaml").getBody())
                .containsEntry("content", RISK)
                .containsEntry("md5", NacosStub.md5(RISK));
    }

    @Test
    void anAdminChangesAConfigWithReasonAndItIsAudited() {
        String changed = "risk:\n  max-orders-per-minute: 5\n";

        ResponseEntity<Map<String, Object>> response =
                put(ADMIN, "risk.yaml", update(changed, "slow down bots", NacosStub.md5(RISK)));

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(field(response, "content")).isEqualTo(changed);
        assertThat(field(response, "md5")).isEqualTo(NacosStub.md5(changed));
        assertThat(NacosStub.CONFIGS).containsEntry("risk.yaml", changed);
        assertThat(AuditRecords.of(jdbc, "CONFIG", "risk.yaml")).singleElement().satisfies(event -> {
            assertThat(event.getAction()).isEqualTo("CONFIG_UPDATE");
            assertThat(event.getResult()).isEqualTo("SUCCESS");
            assertThat(event.getActorType()).isEqualTo("ADMIN");
            assertThat(event.getActorId()).isEqualTo(ADMIN);
            assertThat(event.getReason()).isEqualTo("slow down bots");
            assertThat(event.getBefore()).contains("max-orders-per-minute: 30", NacosStub.md5(RISK));
            assertThat(event.getAfter()).contains("max-orders-per-minute: 5", NacosStub.md5(changed));
        });
    }

    @Test
    void aConfigThatDoesNotExistYetIsCreatedWithoutMd5() {
        assertThat(get(ADMIN, "/api/admin/configs/strategy.yaml").getBody())
                .containsEntry("content", null)
                .containsEntry("md5", null);

        ResponseEntity<Map<String, Object>> created =
                put(ADMIN, "strategy.yaml", update("strategy:\n  max-running: 5\n", "first version", null));

        assertThat(created.getStatusCode().value()).isEqualTo(200);
        assertThat(AuditRecords.of(jdbc, "CONFIG", "strategy.yaml"))
                .singleElement()
                .satisfies(event -> {
                    assertThat(event.getBefore()).isNull();
                    assertThat(event.getAfter()).contains("max-running: 5");
                });
    }

    @Test
    void aConfigChangedSinceItWasReadIsNotOverwritten() {
        String stale = NacosStub.md5(RISK);
        NacosStub.CONFIGS.put("risk.yaml", "risk:\n  max-orders-per-minute: 10\n");

        ResponseEntity<Map<String, Object>> response =
                put(ADMIN, "risk.yaml", update("risk:\n  max-orders-per-minute: 5\n", "mine", stale));
        // Creating a config that exists by now is a conflict too.
        ResponseEntity<Map<String, Object>> create =
                put(ADMIN, "risk.yaml", update("risk:\n  max-orders-per-minute: 5\n", "mine", null));

        assertThat(response.getStatusCode().value()).isEqualTo(409);
        assertThat(field(response, "code")).isEqualTo("CONFIG_CHANGED");
        assertThat(field(create, "code")).isEqualTo("CONFIG_CHANGED");
        assertThat(NacosStub.CONFIGS.get("risk.yaml")).contains("10");
        assertThat(NacosStub.WRITES).hasValue(0);
        assertThat(AuditRecords.of(jdbc, "CONFIG", "risk.yaml"))
                .extracting(e -> e.getResult() + ":" + e.getErrorCode())
                .containsExactly("FAILURE:CONFIG_CHANGED", "FAILURE:CONFIG_CHANGED");
    }

    @Test
    void brokenYamlIsRefusedBeforeNacos() {
        ResponseEntity<Map<String, Object>> response =
                put(ADMIN, "risk.yaml", update("risk:\n  max-orders-per-minute: [5\n", "typo", NacosStub.md5(RISK)));

        assertThat(response.getStatusCode().value()).isEqualTo(400);
        assertThat(field(response, "code")).isEqualTo("INVALID_YAML");
        assertThat(NacosStub.CONFIGS).containsEntry("risk.yaml", RISK);
        assertThat(AuditRecords.of(jdbc, "CONFIG", "risk.yaml"))
                .extracting(e -> e.getResult() + ":" + e.getErrorCode())
                .containsExactly("FAILURE:INVALID_YAML");
    }

    @Test
    void configsOutsideTheWhitelistAreRefused() {
        ResponseEntity<Map<String, Object>> write =
                put(ADMIN, "common.yaml", update("spring: {}\n", "move kafka", NacosStub.md5("x")));

        assertThat(write.getStatusCode().value()).isEqualTo(403);
        assertThat(field(write, "code")).isEqualTo("CONFIG_NOT_MANAGED");
        assertThat(get(ADMIN, "/api/admin/configs/common.yaml").getStatusCode().value())
                .isEqualTo(403);
        assertThat(NacosStub.CONFIGS).containsEntry("common.yaml", "spring:\n  kafka: {}\n");
        // A refused change is recorded as DENIED, without a snapshot of the config.
        assertThat(AuditRecords.of(jdbc, "CONFIG", "common.yaml"))
                .singleElement()
                .satisfies(event -> {
                    assertThat(event.getResult()).isEqualTo("DENIED");
                    assertThat(event.getErrorCode()).isEqualTo("CONFIG_NOT_MANAGED");
                    assertThat(event.getBefore()).isNull();
                });
    }

    @Test
    void reasonIsRequiredAndUsersAreNotAdmins() {
        ResponseEntity<Map<String, Object>> noReason =
                put(ADMIN, "risk.yaml", Map.of("content", RISK, "md5", NacosStub.md5(RISK)));
        ResponseEntity<Map<String, Object>> user = put(ALICE, "risk.yaml", update(RISK, "please", NacosStub.md5(RISK)));

        assertThat(noReason.getStatusCode().value()).isEqualTo(400);
        assertThat(field(noReason, "code")).isEqualTo("VALIDATION_FAILED");
        assertThat(user.getStatusCode().value()).isEqualTo(403);
        assertThat(get(ALICE, "/api/admin/configs").getStatusCode().value()).isEqualTo(403);
        assertThat(NacosStub.WRITES).hasValue(0);
    }

    @Test
    void nacosDownIsServiceUnavailableAndRecorded() {
        NacosStub.down = true;

        ResponseEntity<Map<String, Object>> response =
                put(ADMIN, "risk.yaml", update("risk:\n  max-orders-per-minute: 5\n", "x", NacosStub.md5(RISK)));

        assertThat(response.getStatusCode().value()).isEqualTo(503);
        assertThat(field(response, "code")).isEqualTo("CONFIG_SERVICE_UNAVAILABLE");
        List<AuditEvent> records = AuditRecords.of(jdbc, "CONFIG", "risk.yaml");
        assertThat(records)
                .extracting(e -> e.getResult() + ":" + e.getErrorCode())
                .containsExactly("FAILURE:CONFIG_SERVICE_UNAVAILABLE");
    }
}
