package com.cryptotrading.alpaca;

import static org.assertj.core.api.Assertions.assertThat;

import com.cryptotrading.alpaca.ratelimit.AlpacaRateLimiter;
import com.cryptotrading.alpaca.ratelimit.RedisAlpacaRateLimiter;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.client.RestClient;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * A service with the starter, Redis and Actuator exposes the rate limit rejections (P2-T04) and the state of
 * the circuit breakers (P2-T05) at {@code /actuator/prometheus}.
 */
@Testcontainers
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "spring.cloud.vault.enabled=false",
            "alpaca.key-id=PKPROMETHEUSTEST",
            "alpaca.secret-key=prometheus-test",
            "alpaca.rate-limit.user-capacity=1",
            "management.endpoints.web.exposure.include=prometheus"
        })
class ActuatorPrometheusTest {

    @Container
    @SuppressWarnings("resource") // closed by the Testcontainers extension
    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:8.8.4-alpine").withExposedPorts(6379);

    @DynamicPropertySource
    static void redis(DynamicPropertyRegistry registry) {
        registry.add("spring.data.redis.host", REDIS::getHost);
        registry.add("spring.data.redis.port", () -> REDIS.getMappedPort(6379));
    }

    @Autowired
    AlpacaRateLimiter limiter;

    @LocalServerPort
    int port;

    @Test
    void rateLimitRejectionsAreVisible() {
        assertThat(limiter).isInstanceOf(RedisAlpacaRateLimiter.class);
        assertThat(limiter.tryAcquireUserOrder("carol").allowed()).isTrue();
        assertThat(limiter.tryAcquireUserOrder("carol").allowed()).isFalse();

        assertThat(scrape())
                .contains("# TYPE alpaca_ratelimit_rejected_total counter")
                .containsPattern(
                        "alpaca_ratelimit_rejected_total\\{[^}]*bucket=\"user\"[^}]*priority=\"order\"[^}]*} 1\\.0");
    }

    @Test
    void circuitBreakerStatesAreVisible() {
        assertThat(scrape())
                .containsPattern(
                        "resilience4j_circuitbreaker_state\\{[^}]*name=\"alpaca-trading\"[^}]*state=\"closed\"[^}]*} 1\\.0")
                .containsPattern(
                        "resilience4j_circuitbreaker_state\\{[^}]*name=\"alpaca-market-data\"[^}]*state=\"closed\"[^}]*} 1\\.0")
                .contains("resilience4j_bulkhead_available_concurrent_calls")
                .contains("resilience4j_retry_calls");
    }

    private String scrape() {
        String body = RestClient.create("http://localhost:" + port)
                .get()
                .uri("/actuator/prometheus")
                .retrieve()
                .body(String.class);
        assertThat(body).isNotNull();
        return body;
    }

    @SpringBootConfiguration
    @EnableAutoConfiguration
    static class TestApplication {}
}
