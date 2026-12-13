package com.cryptotrading.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webtestclient.autoconfigure.AutoConfigureWebTestClient;
import org.springframework.cloud.gateway.config.HttpClientProperties;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.reactive.server.EntityExchangeResult;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;
import reactor.core.publisher.Mono;

/**
 * The gateway over real HTTP with Redis in a container, routing to a stand-in backend (a JDK HTTP
 * server that records the headers it receives). Only the JWT decoder is replaced: a bearer token
 * {@code <sub>} is accepted as a token of user {@code <sub>}; the token {@code admin-<x>} also has
 * the {@code admin} role.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureWebTestClient
@Testcontainers
@TestPropertySource(
        locations = "classpath:no-nacos.properties",
        properties = {
            // Small bucket, so a few requests exhaust it (one token refills per second).
            "gateway.rate-limit.replenish-rate=1",
            "gateway.rate-limit.burst-capacity=3",
            "gateway.cors.allowed-origins=http://localhost:5173",
            "spring.cloud.gateway.server.webflux.trusted-proxies=127\\.0\\.0\\.1|0:0:0:0:0:0:0:1",
            "spring.cloud.gateway.server.webflux.routes[0].id=backend",
            "spring.cloud.gateway.server.webflux.routes[0].uri=${test.backend-url}",
            "spring.cloud.gateway.server.webflux.routes[0].predicates[0]=Path=/api/me/**,/api/admin/**",
            "spring.cloud.gateway.server.webflux.routes[0].filters[0]=RequestRateLimiter",
            "spring.cloud.gateway.server.webflux.routes[1].id=backend-api-docs",
            "spring.cloud.gateway.server.webflux.routes[1].uri=${test.backend-url}",
            "spring.cloud.gateway.server.webflux.routes[1].predicates[0]=Path=/api-docs/backend",
            "spring.cloud.gateway.server.webflux.routes[1].filters[0]=SetPath=/v3/api-docs",
            // A route by mistake to a service's internal API: the gateway must still never forward /internal/**.
            "spring.cloud.gateway.server.webflux.routes[2].id=misconfigured-internal",
            "spring.cloud.gateway.server.webflux.routes[2].uri=${test.backend-url}",
            "spring.cloud.gateway.server.webflux.routes[2].predicates[0]=Path=/internal/**"
        })
class GatewayIntegrationTest {

    static final String ALICE = "8d3c5a4e-0b7f-4c1e-9a8b-2f6d1e0c3b4a";
    static final String BOB = "1f2e3d4c-5b6a-4978-8a9b-0c1d2e3f4a5b";
    static final String FRONTEND = "http://localhost:5173";

    @Container
    @ServiceConnection(name = "redis")
    static final GenericContainer<?> REDIS =
            new GenericContainer<>(DockerImageName.parse("redis:8.8.4-alpine")).withExposedPorts(6379);

    /** Last request headers seen by the backend, by path. */
    static final Map<String, HttpHeadersSnapshot> RECEIVED = new ConcurrentHashMap<>();

    static final HttpServer BACKEND = startBackend();

    record HttpHeadersSnapshot(Map<String, List<String>> headers) {
        String first(String name) {
            return headers.entrySet().stream()
                    .filter(e -> e.getKey().equalsIgnoreCase(name))
                    .map(e -> e.getValue().getFirst())
                    .findFirst()
                    .orElse(null);
        }
    }

    static HttpServer startBackend() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
            server.createContext("/", exchange -> {
                RECEIVED.put(
                        exchange.getRequestURI().getPath(),
                        new HttpHeadersSnapshot(Map.copyOf(exchange.getRequestHeaders())));
                byte[] body = "{\"ok\":true}".getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
                exchange.close();
            });
            server.start();
            return server;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @AfterAll
    static void stopBackend() {
        BACKEND.stop(0);
    }

    @DynamicPropertySource
    static void backend(DynamicPropertyRegistry registry) {
        registry.add(
                "test.backend-url",
                () -> "http://127.0.0.1:" + BACKEND.getAddress().getPort());
    }

    @Autowired
    WebTestClient client;

    @Autowired
    ReactiveStringRedisTemplate redis;

    @Autowired
    HttpClientProperties httpClient;

    @MockitoBean
    ReactiveJwtDecoder jwtDecoder;

    @BeforeEach
    void setUp() {
        RECEIVED.clear();
        redis.execute(connection -> connection.serverCommands().flushAll()).blockLast();
        given(jwtDecoder.decode(anyString())).willAnswer(call -> {
            String token = call.getArgument(0);
            List<String> roles = token.startsWith("admin-") ? List.of("user", "admin") : List.of("user");
            return Mono.just(Jwt.withTokenValue(token)
                    .header("alg", "none")
                    .subject(token)
                    .claim("realm_access", Map.of("roles", roles))
                    .issuedAt(Instant.now())
                    .expiresAt(Instant.now().plusSeconds(300))
                    .build());
        });
    }

    WebTestClient.ResponseSpec get(String path, String token) {
        return client.get()
                .uri(path)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .exchange();
    }

    @Test
    void idleBackendConnectionsAreClosedBeforeTomcatClosesThem() {
        // Tomcat's keep-alive timeout is 60 s; reusing a connection it is closing gives a 500.
        assertThat(httpClient.getPool().getMaxIdleTime()).isEqualTo(Duration.ofSeconds(20));
        assertThat(httpClient.getPool().getEvictionInterval()).isEqualTo(Duration.ofSeconds(10));
    }

    @Test
    void withoutTokenIsUnauthorizedProblemWithCorsHeaders() {
        client.get()
                .uri("/api/me")
                .header(HttpHeaders.ORIGIN, FRONTEND)
                .exchange()
                .expectStatus()
                .isUnauthorized()
                .expectHeader()
                .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .expectHeader()
                .valueEquals(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, FRONTEND)
                .expectHeader()
                .exists(HttpHeaders.WWW_AUTHENTICATE)
                .expectBody()
                .jsonPath("$.code")
                .isEqualTo("UNAUTHORIZED")
                .jsonPath("$.status")
                .isEqualTo(401)
                .jsonPath("$.traceId")
                .exists();
        assertThat(RECEIVED).isEmpty();
    }

    @Test
    void validTokenIsRoutedWithTheAuthorizationHeaderUnchanged() {
        get("/api/me", ALICE)
                .expectStatus()
                .isOk()
                .expectHeader()
                .exists("X-RateLimit-Remaining")
                .expectBody()
                .jsonPath("$.ok")
                .isEqualTo(true);

        HttpHeadersSnapshot received = RECEIVED.get("/api/me");
        assertThat(received.first(HttpHeaders.AUTHORIZATION)).isEqualTo("Bearer " + ALICE);
        // The client address for the services (audit, design.md 5.9.2).
        assertThat(received.first("X-Forwarded-For")).isIn("127.0.0.1", "0:0:0:0:0:0:0:1");
        assertThat(received.first("X-Forwarded-Proto")).isEqualTo("http");
        assertThat(received.first("X-Forwarded-Host")).startsWith("localhost:");
    }

    @Test
    void rateLimitIsPerUser() {
        // The burst of 3 passes. A token refills every second, so on a slow machine a few more may pass before
        // the bucket runs dry; the limiter must still refuse soon after.
        int allowed = 0;
        EntityExchangeResult<String> refused;
        while (true) {
            EntityExchangeResult<String> result =
                    get("/api/me", ALICE).expectBody(String.class).returnResult();
            if (!result.getStatus().is2xxSuccessful()) {
                refused = result;
                break;
            }
            allowed++;
            assertThat(allowed).as("requests allowed before the limit").isLessThan(10);
        }
        assertThat(allowed).isGreaterThanOrEqualTo(3);

        assertThat(refused.getStatus()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(refused.getResponseHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON);
        assertThat(refused.getResponseHeaders().getFirst("X-RateLimit-Remaining"))
                .isEqualTo("0");
        assertThat(refused.getResponseBody())
                .contains("\"code\":\"TOO_MANY_REQUESTS\"")
                .contains("\"instance\":\"/api/me\"");

        // Another user still has a full bucket.
        get("/api/me", BOB).expectStatus().isOk();
        // One bucket per user, under the key of design.md 6.3.
        assertThat(redis.hasKey("gw:rl:{" + ALICE + "}:tokens").block()).isTrue();
        assertThat(redis.opsForValue().get("gw:rl:{" + ALICE + "}:tokens").block())
                .isEqualTo("0");
        assertThat(redis.opsForValue().get("gw:rl:{" + BOB + "}:tokens").block())
                .isEqualTo("2");
    }

    @Test
    void adminPathsNeedTheAdminRole() {
        get("/api/admin/platform", ALICE)
                .expectStatus()
                .isForbidden()
                .expectBody()
                .jsonPath("$.code")
                .isEqualTo("FORBIDDEN");
        get("/api/admin/platform", "admin-" + BOB).expectStatus().isOk();
    }

    @Test
    void internalPathsAreNotRouted() {
        get("/internal/accounts/x/provision", ALICE)
                .expectStatus()
                .isNotFound()
                .expectHeader()
                .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .expectBody()
                .jsonPath("$.code")
                .isEqualTo("NOT_FOUND");
        assertThat(RECEIVED).isEmpty();
    }

    @Test
    void corsPreflightFromTheFrontendIsAllowed() {
        client.options()
                .uri("/api/me/preferences")
                .header(HttpHeaders.ORIGIN, FRONTEND)
                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "PUT")
                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_HEADERS, "authorization,content-type")
                .exchange()
                .expectStatus()
                .isOk()
                .expectHeader()
                .valueEquals(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, FRONTEND)
                .expectHeader()
                .exists(HttpHeaders.ACCESS_CONTROL_ALLOW_METHODS);
        assertThat(RECEIVED).isEmpty();
    }

    @Test
    void corsFromOtherOriginsIsRejected() {
        client.options()
                .uri("/api/me")
                .header(HttpHeaders.ORIGIN, "http://evil.example")
                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "GET")
                .exchange()
                .expectStatus()
                .isForbidden()
                .expectHeader()
                .doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN);
    }

    @Test
    void apiDocumentsAndSwaggerUiAreAnonymous() {
        client.get().uri("/api-docs/backend").exchange().expectStatus().isOk();
        assertThat(RECEIVED).containsKey("/v3/api-docs");

        client.get().uri("/swagger-ui/index.html").exchange().expectStatus().isOk();
        client.get()
                .uri("/v3/api-docs/swagger-config")
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody()
                .jsonPath("$.oauth2RedirectUrl")
                .value(url -> assertThat((String) url).endsWith("/swagger-ui/oauth2-redirect.html"));
        client.get().uri("/actuator/health").exchange().expectStatus().isOk();
    }

    @ParameterizedTest
    @ValueSource(strings = {"/internal/accounts/u1/provision", "/internal", "/internal/", "/internal//freezes/1"})
    void internalApisAreNeverForwardedEvenWithARouteForThem(String path) {
        // With a valid user token, without a token, by POST: always 404 Problem Details, and the backend sees nothing.
        get(path, ALICE)
                .expectStatus()
                .isNotFound()
                .expectHeader()
                .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .expectBody()
                .jsonPath("$.code")
                .isEqualTo("NOT_FOUND");
        client.get().uri(path).exchange().expectStatus().isNotFound();
        client.post()
                .uri(path)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + ALICE)
                .exchange()
                .expectStatus()
                .isNotFound();

        assertThat(RECEIVED).isEmpty();
    }
}
