package com.cryptotrading.common.kafka.outbox;

import io.micrometer.tracing.Span;
import io.micrometer.tracing.TraceContext;
import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.propagation.Propagator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;
import org.springframework.beans.factory.ObjectProvider;

/**
 * {@link OutboxTracing} with Micrometer Tracing. The tracer and propagator are looked up on use, so the outbox
 * works the same whether or not the service configures tracing.
 */
class MicrometerOutboxTracing implements OutboxTracing {

    static final String SPAN_NAME = "outbox send";

    private final ObjectProvider<Tracer> tracer;
    private final ObjectProvider<Propagator> propagator;

    MicrometerOutboxTracing(ObjectProvider<Tracer> tracer, ObjectProvider<Propagator> propagator) {
        this.tracer = tracer;
        this.propagator = propagator;
    }

    @Override
    public Map<String, String> currentContext() {
        Tracer currentTracer = tracer.getIfAvailable();
        Propagator currentPropagator = propagator.getIfAvailable();
        if (currentTracer == null || currentPropagator == null) {
            return Map.of();
        }
        TraceContext context = currentTracer.currentTraceContext().context();
        if (context == null) {
            return Map.of();
        }
        Map<String, String> headers = new LinkedHashMap<>();
        currentPropagator.inject(context, headers, (carrier, key, value) -> {
            if (carrier != null) {
                carrier.put(key, value);
            }
        });
        return headers;
    }

    @Override
    public <T> CompletableFuture<T> send(Map<String, String> headers, Supplier<CompletableFuture<T>> send) {
        Tracer currentTracer = tracer.getIfAvailable();
        Propagator currentPropagator = propagator.getIfAvailable();
        if (currentTracer == null
                || currentPropagator == null
                || currentPropagator.fields().stream().noneMatch(headers::containsKey)) {
            return send.get();
        }
        Span span = currentPropagator
                .extract(headers, (carrier, key) -> carrier.get(key))
                .name(SPAN_NAME)
                .start();
        CompletableFuture<T> result;
        try (Tracer.SpanInScope scope = currentTracer.withSpan(span)) {
            result = send.get();
        } catch (RuntimeException e) {
            span.error(e);
            span.end();
            throw e;
        }
        return result.whenComplete((value, error) -> {
            if (error != null) {
                span.error(error);
            }
            span.end();
        });
    }
}
