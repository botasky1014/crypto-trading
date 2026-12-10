package com.cryptotrading.common.observability;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;

class ObservabilityDefaultsTest {

    private final ObservabilityDefaults defaults = new ObservabilityDefaults();

    @Test
    void appliesTheDefaults() {
        StandardEnvironment environment = new StandardEnvironment();
        defaults.postProcessEnvironment(environment, new SpringApplication());

        assertThat(environment.getProperty("management.endpoints.web.exposure.include"))
                .isEqualTo("health,info,prometheus");
        assertThat(environment.getProperty("logging.structured.format.console")).isEqualTo("ecs");
        // Every trace is exported; the Collector samples (P8-T02).
        assertThat(environment.getProperty("management.tracing.sampling.probability"))
                .isEqualTo("1.0");
        assertThat(environment.getProperty("management.observations.enable.tasks.scheduled"))
                .isEqualTo("false");
        // Histograms of the latencies in design.md 9.3 (P8-T04: grpc_server_seconds).
        assertThat(environment.getProperty("management.metrics.distribution.percentiles-histogram.grpc.server"))
                .isEqualTo("true");
        // The OTLP endpoint comes from Nacos, never from the defaults.
        assertThat(environment.getProperty("management.opentelemetry.tracing.export.otlp.endpoint"))
                .isNull();
    }

    @Test
    void serviceConfigurationWins() {
        StandardEnvironment environment = new StandardEnvironment();
        environment
                .getPropertySources()
                .addFirst(new MapPropertySource(
                        "service", java.util.Map.of("management.endpoints.web.exposure.include", "health")));
        defaults.postProcessEnvironment(environment, new SpringApplication());

        assertThat(environment.getProperty("management.endpoints.web.exposure.include"))
                .isEqualTo("health");
    }

    @Test
    void instanceTagFallsBackToLocalhostAndDefaultPort() {
        StandardEnvironment environment = new StandardEnvironment();
        defaults.postProcessEnvironment(environment, new SpringApplication());

        assertThat(environment.getProperty("management.metrics.tags.instance")).isEqualTo("localhost:8080");
    }

    @Test
    void devProfileAlsoLogsToTheServiceFile() {
        StandardEnvironment environment = new StandardEnvironment();
        environment
                .getPropertySources()
                .addFirst(new MapPropertySource(
                        "service",
                        java.util.Map.of("spring.application.name", "order", "CRYPTO_TRADING_LOG_DIR", "/repo/logs")));
        environment.setActiveProfiles("mock", "dev");
        defaults.postProcessEnvironment(environment, new SpringApplication());

        assertThat(environment.getProperty("logging.file.name")).isEqualTo("/repo/logs/order.json");
        assertThat(environment.getProperty("logging.structured.format.file")).isEqualTo("ecs");
    }

    @Test
    void withoutDevProfileThereIsNoLogFile() {
        StandardEnvironment environment = new StandardEnvironment();
        environment.setActiveProfiles("mock");
        defaults.postProcessEnvironment(environment, new SpringApplication());

        assertThat(environment.getProperty("logging.file.name")).isNull();
        assertThat(environment.getProperty("logging.structured.format.file")).isNull();
    }
}
