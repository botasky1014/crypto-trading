package com.cryptotrading.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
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

    @Autowired
    JdbcTemplate jdbc;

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
    }

    @Test
    void requestWithoutTokenIsRejectedBeforeAnyWrite() {
        ResponseEntity<Map<String, Object>> response =
                client.get().uri("/api/me").retrieve().toEntity(BODY);

        assertThat(response.getStatusCode().value()).isEqualTo(401);
        assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON);
        assertThat(response.getBody()).containsEntry("code", "UNAUTHORIZED");
    }

    private static Map<String, Object> mapOf(String priceColor) {
        Map<String, Object> preferences = new HashMap<>();
        preferences.put("language", null);
        preferences.put("theme", null);
        preferences.put("priceColor", priceColor);
        return preferences;
    }
}
