package com.cryptotrading.alpaca.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;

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

/** A service with the starter, Redis and Actuator exposes the rejection counter to Prometheus. */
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
class RateLimiterPrometheusTest {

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
    void rejectionsAreVisibleAtTheActuatorEndpoint() {
        assertThat(limiter).isInstanceOf(RedisAlpacaRateLimiter.class);
        assertThat(limiter.tryAcquireUserOrder("carol").allowed()).isTrue();
        assertThat(limiter.tryAcquireUserOrder("carol").allowed()).isFalse();

        String scrape = RestClient.create("http://localhost:" + port)
                .get()
                .uri("/actuator/prometheus")
                .retrieve()
                .body(String.class);

        assertThat(scrape)
                .contains("# TYPE alpaca_ratelimit_rejected_total counter")
                .containsPattern(
                        "alpaca_ratelimit_rejected_total\\{[^}]*bucket=\"user\"[^}]*priority=\"order\"[^}]*} 1\\.0");
    }

    @SpringBootConfiguration
    @EnableAutoConfiguration
    static class TestApplication {}
}
