package com.cryptotrading.outboxit;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.otel.bridge.OtelCurrentTraceContext;
import io.micrometer.tracing.otel.bridge.OtelPropagator;
import io.micrometer.tracing.otel.bridge.OtelTracer;
import io.micrometer.tracing.propagation.Propagator;
import io.opentelemetry.api.trace.propagation.W3CTraceContextPropagator;
import io.opentelemetry.context.propagation.ContextPropagators;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.kafka.config.TopicBuilder;

/**
 * A service with an outbox: PostgreSQL (Flyway creates table outbox), Kafka, metrics, and tracing through the
 * OpenTelemetry bridge (what P8 adds to the services) with the finished spans kept in memory. Outside the library's
 * packages, so the other integration test's application does not pick it up.
 */
@SpringBootApplication
public class OutboxTestApplication {

    static final String TRADES = "md.trades";
    /** Not created at startup: the retry test creates it while a message waits for it. */
    static final String QUOTES = "md.quotes";

    @Bean
    NewTopic trades() {
        return TopicBuilder.name(TRADES).partitions(6).build();
    }

    @Bean
    MeterRegistry meterRegistry() {
        return new SimpleMeterRegistry();
    }

    @Bean
    InMemorySpanExporter spanExporter() {
        return InMemorySpanExporter.create();
    }

    @Bean(destroyMethod = "close")
    SdkTracerProvider tracerProvider(InMemorySpanExporter spanExporter) {
        return SdkTracerProvider.builder()
                .addSpanProcessor(SimpleSpanProcessor.create(spanExporter))
                .build();
    }

    @Bean
    Tracer tracer(SdkTracerProvider tracerProvider) {
        return new OtelTracer(tracerProvider.get("outbox-it"), new OtelCurrentTraceContext(), event -> {});
    }

    @Bean
    Propagator propagator(SdkTracerProvider tracerProvider) {
        return new OtelPropagator(
                ContextPropagators.create(W3CTraceContextPropagator.getInstance()), tracerProvider.get("outbox-it"));
    }
}
