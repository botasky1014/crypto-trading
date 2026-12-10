package com.cryptotrading.common.observability;

import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.boot.EnvironmentPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;

/**
 * Default observability settings shared by every service (design.md 9.2). Added with the lowest
 * precedence, so any value in application.yml, Nacos, environment variables or command-line
 * arguments wins.
 */
public class ObservabilityDefaults implements EnvironmentPostProcessor {

    static final String PROPERTY_SOURCE_NAME = "commonObservabilityDefaults";

    static final Map<String, Object> DEFAULTS = defaults();

    /** Profile of a service run locally ({@code bootRun} / IDE, P8-T03). */
    static final String DEV_PROFILE = "dev";

    static final String DEV_LOGGING_SOURCE_NAME = "commonObservabilityDevLogging";

    /**
     * In the {@code dev} profile the ECS JSON log also goes to {@code <dir>/<spring.application.name>.json}, which
     * Alloy collects (design.md 9.2): standard output of a process in the IDE cannot be collected. {@code bootRun}
     * sets the directory ({@code CRYPTO_TRADING_LOG_DIR}, the repository's logs/); the file name is the Loki label
     * {@code service_name}. Rotated files ({@code .gz}) are not collected.
     */
    static final Map<String, Object> DEV_LOGGING = Map.of(
            "logging.file.name", "${CRYPTO_TRADING_LOG_DIR:logs}/${spring.application.name}.json",
            "logging.structured.format.file", "ecs",
            "logging.logback.rollingpolicy.max-file-size", "20MB",
            "logging.logback.rollingpolicy.max-history", "3",
            "logging.logback.rollingpolicy.total-size-cap", "100MB");

    private static Map<String, Object> defaults() {
        Map<String, Object> map = new LinkedHashMap<>();
        // Endpoints scraped or probed by the platform; everything else stays hidden.
        map.put("management.endpoints.web.exposure.include", "health,info,prometheus");
        // liveness / readiness groups (/actuator/health/liveness, /actuator/health/readiness)
        // outside Kubernetes too, so Compose and k3d use the same probes.
        map.put("management.endpoint.health.probes.enabled", "true");
        // Common tags on every metric. `instance` is <host>:<port>, where <host> is what Spring Cloud
        // resolves as the local address (an IP locally, the same one the service registers in Nacos);
        // Prometheus keeps it because the scrape job uses honor_labels. Revisited for Pods in P9.
        map.put("management.metrics.tags.application", "${spring.application.name}");
        map.put("management.metrics.tags.instance", "${spring.cloud.client.hostname:localhost}:${server.port:8080}");
        // Histogram buckets for HTTP latency, so dashboards can compute P50 / P99 across instances.
        map.put("management.metrics.distribution.percentiles-histogram.http.server.requests", "true");
        // Same for the Alpaca REST calls (alpaca_http_requests_seconds, Trading dashboard, P5-T11).
        map.put("management.metrics.distribution.percentiles-histogram.alpaca.http.requests", "true");
        // And the gRPC server calls (grpc_server_seconds, risk; a Histogram in design.md 9.3, P8-T04).
        map.put("management.metrics.distribution.percentiles-histogram.grpc.server", "true");
        // Structured JSON logs in ECS format; service.name comes from spring.application.name.
        map.put("logging.structured.format.console", "ecs");

        // Tracing (P8-T02, design.md 9.5). Every trace is recorded and exported: the OTel Collector decides which
        // ones to keep (tail sampling: errors, slow requests, 10% of the rest). The OTLP endpoint is not a default:
        // management.opentelemetry.tracing.export.otlp.endpoint comes from Nacos common.yaml, so tests and tools
        // without Nacos export nothing.
        map.put("management.tracing.sampling.probability", "1.0");
        // Polling jobs (outbox, submit_outbox every 200 ms, leases) would each start a trace per run; the work they
        // do for a request continues that request's trace instead (TraceContinuation). Spring Security's filter
        // observations add a dozen spans to every request without telling much.
        map.put("management.observations.enable.tasks.scheduled", "false");
        map.put("management.observations.enable.spring.security", "false");
        // JDBC spans (datasource-micrometer): connection and statement, not every ResultSet call; no parameter
        // values (they can contain user data). Its OpenTelemetry metrics are off: JDBC is only traced, database
        // metrics come from Hikari and the PostgreSQL exporter (P8-T05).
        map.put("jdbc.includes", "CONNECTION,QUERY");
        map.put("jdbc.datasource-proxy.include-parameter-values", "false");
        map.put("jdbc.opentelemetry.metrics.enabled", "false");
        return Map.copyOf(map);
    }

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        if (!environment.getPropertySources().contains(PROPERTY_SOURCE_NAME)) {
            environment.getPropertySources().addLast(new MapPropertySource(PROPERTY_SOURCE_NAME, DEFAULTS));
        }
        // Runs after the config data processor, so profiles from application.yml and the environment are known.
        if (environment.matchesProfiles(DEV_PROFILE)
                && !environment.getPropertySources().contains(DEV_LOGGING_SOURCE_NAME)) {
            environment.getPropertySources().addLast(new MapPropertySource(DEV_LOGGING_SOURCE_NAME, DEV_LOGGING));
        }
    }
}
