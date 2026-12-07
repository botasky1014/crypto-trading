package com.cryptotrading.common.kafka.outbox;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.propagation.Propagator;
import io.opentelemetry.sdk.trace.data.SpanData;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.support.StaticListableBeanFactory;

class MicrometerOutboxTracingTest {

    final OtelTestTracing otel = new OtelTestTracing();

    private MicrometerOutboxTracing tracing(boolean withTracer) {
        StaticListableBeanFactory beans = new StaticListableBeanFactory();
        if (withTracer) {
            beans.addBean("tracer", otel.tracer);
            beans.addBean("propagator", otel.propagator);
        }
        ObjectProvider<Tracer> tracer = beans.getBeanProvider(Tracer.class);
        ObjectProvider<Propagator> propagator = beans.getBeanProvider(Propagator.class);
        return new MicrometerOutboxTracing(tracer, propagator);
    }

    @Test
    void currentContextIsCapturedAsTraceparent() {
        Span business = otel.tracer.nextSpan().name("business").start();
        Map<String, String> headers;
        try (Tracer.SpanInScope scope = otel.tracer.withSpan(business)) {
            headers = tracing(true).currentContext();
        } finally {
            business.end();
        }

        // Version 00, the business span as parent, then the trace flags.
        assertThat(headers.get("traceparent"))
                .startsWith("00-" + business.context().traceId() + "-"
                        + business.context().spanId() + "-");
    }

    @Test
    void noContextWithoutASpanOrWithoutTracing() {
        assertThat(tracing(true).currentContext()).isEmpty();
        assertThat(tracing(false).currentContext()).isEmpty();
    }

    @Test
    void sendRunsInAChildSpanOfTheStoredContext() {
        Span business = otel.tracer.nextSpan().name("business").start();
        business.end();
        Map<String, String> headers = Map.of(
                "traceparent",
                "00-" + business.context().traceId() + "-" + business.context().spanId() + "-01");
        AtomicReference<String> traceIdDuringSend = new AtomicReference<>();

        CompletableFuture<String> result = tracing(true).send(headers, () -> {
            traceIdDuringSend.set(otel.tracer.currentSpan().context().traceId());
            return CompletableFuture.completedFuture("ok");
        });

        assertThat(result).isCompletedWithValue("ok");
        assertThat(traceIdDuringSend.get()).isEqualTo(business.context().traceId());
        SpanData send = otel.spans.getFinishedSpanItems().stream()
                .filter(span -> span.getName().equals(MicrometerOutboxTracing.SPAN_NAME))
                .findFirst()
                .orElseThrow();
        assertThat(send.getTraceId()).isEqualTo(business.context().traceId());
        assertThat(send.getParentSpanId()).isEqualTo(business.context().spanId());
    }

    @Test
    void sendWithoutStoredContextStartsNoSpan() {
        CompletableFuture<String> result =
                tracing(true).send(Map.of("x-backfill", "true"), () -> CompletableFuture.completedFuture("ok"));

        assertThat(result).isCompletedWithValue("ok");
        assertThat(otel.spans.getFinishedSpanItems()).isEmpty();
    }
}
