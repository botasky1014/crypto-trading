package com.cryptotrading.common.observability.tracing;

import io.micrometer.tracing.Span;
import io.micrometer.tracing.TraceContext;
import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.propagation.Propagator;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.ObjectProvider;

/**
 * {@link TraceContinuation} with Micrometer Tracing and W3C trace context. The tracer and propagator are looked up on
 * use, so it also works where tracing is switched off (then it does nothing).
 */
class MicrometerTraceContinuation implements TraceContinuation {

    static final String TRACEPARENT = "traceparent";

    /** version-traceId-spanId-flags; an all-zero trace or span id is invalid (W3C Trace Context). */
    private static final Pattern VALID =
            Pattern.compile("^[0-9a-f]{2}-(?!0{32})[0-9a-f]{32}-(?!0{16})[0-9a-f]{16}-[0-9a-f]{2}$");

    private final ObjectProvider<Tracer> tracer;
    private final ObjectProvider<Propagator> propagator;

    MicrometerTraceContinuation(ObjectProvider<Tracer> tracer, ObjectProvider<Propagator> propagator) {
        this.tracer = tracer;
        this.propagator = propagator;
    }

    @Override
    public @Nullable String currentTraceParent() {
        Tracer currentTracer = tracer.getIfAvailable();
        Propagator currentPropagator = propagator.getIfAvailable();
        if (currentTracer == null || currentPropagator == null) {
            return null;
        }
        TraceContext context = currentTracer.currentTraceContext().context();
        if (context == null) {
            return null;
        }
        Map<String, String> headers = new HashMap<>();
        currentPropagator.inject(context, headers, (carrier, key, value) -> {
            if (carrier != null) {
                carrier.put(key, value);
            }
        });
        String traceParent = headers.get(TRACEPARENT);
        return traceParent != null && VALID.matcher(traceParent).matches() ? traceParent : null;
    }

    @Override
    public <T extends @Nullable Object> T inSpan(String name, @Nullable String traceParent, Supplier<T> work) {
        Tracer currentTracer = tracer.getIfAvailable();
        Propagator currentPropagator = propagator.getIfAvailable();
        if (currentTracer == null || currentPropagator == null) {
            return work.get();
        }
        Span span = traceParent != null && VALID.matcher(traceParent).matches()
                ? currentPropagator
                        .extract(Map.of(TRACEPARENT, traceParent), (carrier, key) -> carrier.get(key))
                        .name(name)
                        .start()
                : currentTracer.nextSpan().name(name).start();
        try (Tracer.SpanInScope scope = currentTracer.withSpan(span)) {
            return work.get();
        } catch (RuntimeException | Error e) {
            span.error(e);
            throw e;
        } finally {
            span.end();
        }
    }
}
