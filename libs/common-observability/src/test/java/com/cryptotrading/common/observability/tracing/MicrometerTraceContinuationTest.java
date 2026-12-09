package com.cryptotrading.common.observability.tracing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.otel.bridge.OtelCurrentTraceContext;
import io.micrometer.tracing.otel.bridge.OtelPropagator;
import io.micrometer.tracing.otel.bridge.OtelTracer;
import io.micrometer.tracing.propagation.Propagator;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.api.trace.propagation.W3CTraceContextPropagator;
import io.opentelemetry.context.propagation.ContextPropagators;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;

class MicrometerTraceContinuationTest {

    final InMemorySpanExporter spans = InMemorySpanExporter.create();
    final Tracer tracer;
    final Propagator propagator;

    MicrometerTraceContinuationTest() {
        SdkTracerProvider provider = SdkTracerProvider.builder()
                .addSpanProcessor(SimpleSpanProcessor.create(spans))
                .build();
        io.opentelemetry.api.trace.Tracer otel = provider.get("test");
        tracer = new OtelTracer(otel, new OtelCurrentTraceContext(), event -> {});
        propagator = new OtelPropagator(ContextPropagators.create(W3CTraceContextPropagator.getInstance()), otel);
    }

    private TraceContinuation continuation(boolean withTracing) {
        StaticListableBeanFactory beans = new StaticListableBeanFactory();
        if (withTracing) {
            beans.addBean("tracer", tracer);
            beans.addBean("propagator", propagator);
        }
        return new MicrometerTraceContinuation(
                beans.getBeanProvider(Tracer.class), beans.getBeanProvider(Propagator.class));
    }

    @Test
    void currentTraceParentIsTheW3cHeaderOfTheCurrentSpan() {
        Span request = tracer.nextSpan().name("request").start();
        String traceParent;
        try (Tracer.SpanInScope scope = tracer.withSpan(request)) {
            traceParent = continuation(true).currentTraceParent();
        } finally {
            request.end();
        }

        assertThat(traceParent)
                .hasSize(55)
                .startsWith("00-" + request.context().traceId() + "-"
                        + request.context().spanId() + "-");
    }

    @Test
    void nothingToCaptureWithoutASpanOrWithoutTracing() {
        assertThat(continuation(true).currentTraceParent()).isNull();
        assertThat(continuation(false).currentTraceParent()).isNull();
    }

    @Test
    void storedContextBecomesTheParentOnAnotherThread() throws InterruptedException {
        Span request = tracer.nextSpan().name("request").start();
        String traceParent;
        try (Tracer.SpanInScope scope = tracer.withSpan(request)) {
            traceParent = continuation(true).currentTraceParent();
        } finally {
            request.end();
        }
        AtomicReference<String> traceIdInWork = new AtomicReference<>();

        Thread worker = Thread.ofVirtual()
                .start(() -> continuation(true)
                        .inSpan(
                                "order submit",
                                traceParent,
                                () -> traceIdInWork.set(
                                        tracer.currentSpan().context().traceId())));
        worker.join();

        assertThat(traceIdInWork.get()).isEqualTo(request.context().traceId());
        SpanData submit = finished("order submit");
        assertThat(submit.getTraceId()).isEqualTo(request.context().traceId());
        assertThat(submit.getParentSpanId()).isEqualTo(request.context().spanId());
    }

    @Test
    void withoutAValidStoredContextTheSpanIsAChildOfTheCurrentOneOrANewTrace() {
        String result = continuation(true).inSpan("standalone", "not-a-traceparent", () -> "done");

        assertThat(result).isEqualTo("done");
        assertThat(finished("standalone").getParentSpanId()).isEqualTo("0000000000000000");

        Span outer = tracer.nextSpan().name("outer").start();
        try (Tracer.SpanInScope scope = tracer.withSpan(outer)) {
            continuation(true).inSpan("inner", null, () -> {});
        } finally {
            outer.end();
        }
        assertThat(finished("inner").getParentSpanId())
                .isEqualTo(outer.context().spanId());
    }

    @Test
    void anExceptionIsRecordedAndRethrown() {
        assertThatThrownBy(() -> continuation(true).inSpan("failing", null, () -> {
                    throw new IllegalStateException("boom");
                }))
                .isInstanceOf(IllegalStateException.class);

        assertThat(finished("failing").getStatus().getStatusCode()).isEqualTo(StatusCode.ERROR);
    }

    @Test
    void withoutTracingTheWorkJustRuns() {
        assertThat(continuation(false).inSpan("x", null, () -> 42)).isEqualTo(42);
        assertThat(spans.getFinishedSpanItems()).isEmpty();
    }

    private SpanData finished(String name) {
        return spans.getFinishedSpanItems().stream()
                .filter(span -> span.getName().equals(name))
                .findFirst()
                .orElseThrow();
    }
}
