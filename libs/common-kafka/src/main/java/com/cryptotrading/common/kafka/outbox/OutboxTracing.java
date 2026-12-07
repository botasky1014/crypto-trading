package com.cryptotrading.common.kafka.outbox;

import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

/**
 * Carries the trace context from the business transaction to the delivery (design.md 9.5): captured as message
 * headers when the message is written, and the parent of the send when it is delivered. Without tracing on the
 * classpath (before P8) there is no context to carry.
 */
interface OutboxTracing {

    OutboxTracing NONE = new OutboxTracing() {
        @Override
        public Map<String, String> currentContext() {
            return Map.of();
        }

        @Override
        public <T> CompletableFuture<T> send(Map<String, String> headers, Supplier<CompletableFuture<T>> send) {
            return send.get();
        }
    };

    /** Headers describing the current trace context (e.g. {@code traceparent}); empty when there is none. */
    Map<String, String> currentContext();

    /** Runs the send as a child of the context stored in {@code headers}, when there is one. */
    <T> CompletableFuture<T> send(Map<String, String> headers, Supplier<CompletableFuture<T>> send);
}
