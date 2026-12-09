package com.cryptotrading.common.observability.tracing;

import com.cryptotrading.common.observability.logging.LogFields;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationPredicate;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.propagation.Propagator;
import java.util.List;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

/**
 * Tracing conventions of every service (P8-T02, design.md 9.5): {@link TraceContinuation}, and observation filters
 * that keep traces readable:
 *
 * <ul>
 *   <li>JDBC and Redis observations are recorded only inside a span (a request, a Kafka record, a continued trace).
 *       Without one every query of a polling job would be a trace of its own.
 *   <li>Requests to the Actuator endpoints (Prometheus scrapes, health probes) are not observed.
 * </ul>
 *
 * Scheduled task and Spring Security observations are switched off in {@code ObservabilityDefaults}. A dropped
 * observation records neither a span nor its metric; none of these metrics is used by a dashboard or an alert.
 */
@AutoConfiguration(
        beforeName =
                "org.springframework.boot.micrometer.tracing.opentelemetry.autoconfigure.OpenTelemetryTracingAutoConfiguration")
public class TracingAutoConfiguration {

    /** Observations (name or name prefix) that are kept only inside a span. */
    static final List<String> CHILD_ONLY = List.of("jdbc", "lettuce", "redis");

    @Bean
    @ConditionalOnMissingBean
    TraceContinuation traceContinuation(ObjectProvider<Tracer> tracer, ObjectProvider<Propagator> propagator) {
        return new MicrometerTraceContinuation(tracer, propagator);
    }

    @Bean
    ObservationPredicate childOnlyObservations(ObjectProvider<Tracer> tracer) {
        return (name, context) -> !matches(name, CHILD_ONLY) || hasParent(context, tracer);
    }

    static boolean matches(String name, List<String> prefixes) {
        for (String prefix : prefixes) {
            if (name.equals(prefix) || name.startsWith(prefix + ".")) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasParent(Observation.Context context, ObjectProvider<Tracer> tracer) {
        // datasource-micrometer sets the parent itself (a query's parent is its connection observation), and a
        // dropped observation (e.g. a disabled scheduled task) is a no-op parent: neither counts as a span.
        if (context.getParentObservation() instanceof Observation parent && !parent.isNoop()) {
            return true;
        }
        Tracer current = tracer.getIfAvailable();
        if (current == null) {
            return false;
        }
        // Tracer.NOOP answers a no-op span rather than null.
        Span span = current.currentSpan();
        return span != null && !span.isNoop();
    }

    /**
     * Puts the trace and span ID into the MDC as {@code trace.id} / {@code span.id} (design.md 9.5) instead of
     * Micrometer's {@code traceId} / {@code spanId}: Spring Boot's ECS log format nests dotted MDC keys, so log lines
     * carry the ECS fields {@code "trace":{"id":...}} and {@code "span":{"id":...}} like {@code user.id} and
     * {@code order.id} ({@code LogFields}). Replaces Spring Boot's listener (same type, missing-bean condition).
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "io.micrometer.tracing.otel.bridge.Slf4JEventListener")
    static class EcsTraceFields {

        @Bean
        @ConditionalOnMissingBean
        io.micrometer.tracing.otel.bridge.Slf4JEventListener otelSlf4JEventListener() {
            return new io.micrometer.tracing.otel.bridge.Slf4JEventListener(LogFields.TRACE_ID, LogFields.SPAN_ID);
        }
    }

    static String actuatorPath(Environment environment) {
        String base = environment.getProperty("management.endpoints.web.base-path", "/actuator");
        return base.endsWith("/") ? base : base + "/";
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(
            name = {
                "org.springframework.http.server.observation.ServerRequestObservationContext",
                "jakarta.servlet.http.HttpServletRequest"
            })
    static class ServletRequests {

        @Bean
        ObservationPredicate actuatorServerRequests(Environment environment) {
            String prefix = actuatorPath(environment);
            return (name, context) ->
                    !(context instanceof org.springframework.http.server.observation.ServerRequestObservationContext c)
                            || c.getCarrier() == null
                            || !(c.getCarrier().getRequestURI() + "/").startsWith(prefix);
        }
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "org.springframework.http.server.reactive.observation.ServerRequestObservationContext")
    static class ReactiveRequests {

        @Bean
        ObservationPredicate actuatorReactiveServerRequests(Environment environment) {
            String prefix = actuatorPath(environment);
            return (name, context) -> !(context
                            instanceof
                            org.springframework.http.server.reactive.observation.ServerRequestObservationContext c)
                    || c.getCarrier() == null
                    || !(c.getCarrier().getPath().value() + "/").startsWith(prefix);
        }
    }
}
