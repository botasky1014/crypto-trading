package com.cryptotrading.common.observability.tracing;

import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;

/**
 * Carries a trace across a boundary that Spring does not instrument (design.md 9.5, P8-T02): a row that is
 * processed later by a job, a queue handed to another thread, an Alpaca stream message that belongs to an order of
 * an earlier request. Capture {@link #currentTraceParent()} where the work is created, store it with the work, and
 * run the work with {@link #inSpan}.
 *
 * <p>Without tracing (tests, tracing disabled) nothing is captured and the work runs as it is.
 */
public interface TraceContinuation {

    /** Does nothing: no context is captured, work runs without a span. */
    TraceContinuation NONE = new TraceContinuation() {
        @Override
        public @Nullable String currentTraceParent() {
            return null;
        }

        @Override
        public <T extends @Nullable Object> T inSpan(String name, @Nullable String traceParent, Supplier<T> work) {
            return work.get();
        }
    };

    /** The W3C {@code traceparent} of the current span, or null when there is none. At most 55 characters. */
    @Nullable
    String currentTraceParent();

    /**
     * Runs {@code work} in a new span named {@code name}. Its parent is the stored {@code traceParent} when that is a
     * valid W3C trace context header, otherwise the current span, and a new trace when there is neither. An
     * exception is recorded on the span and rethrown.
     */
    <T extends @Nullable Object> T inSpan(String name, @Nullable String traceParent, Supplier<T> work);

    /** {@link #inSpan(String, String, Supplier)} without a result. */
    default void inSpan(String name, @Nullable String traceParent, Runnable work) {
        inSpan(name, traceParent, () -> {
            work.run();
            return null;
        });
    }
}
