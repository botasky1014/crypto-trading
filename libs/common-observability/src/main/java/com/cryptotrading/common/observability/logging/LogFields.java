package com.cryptotrading.common.observability.logging;

import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.slf4j.MDC;

/**
 * MDC keys of the fixed log fields (design.md 9.5). Spring Boot's ECS format nests dotted keys, so {@code user.id}
 * is written as {@code "user":{"id":...}}. {@code trace.id} / {@code span.id} are set by tracing, {@code service.name}
 * by Spring Boot; {@code user.id} by common-web for authenticated requests; {@code order.id} by the code working on
 * one order:
 *
 * <pre>{@code
 * try (var ignored = LogFields.orderId(orderId)) {
 *     ...
 * }
 * }</pre>
 */
public final class LogFields {

    public static final String TRACE_ID = "trace.id";
    public static final String SPAN_ID = "span.id";
    public static final String USER_ID = "user.id";
    public static final String ORDER_ID = "order.id";

    private LogFields() {}

    /** Sets {@code order.id} until the returned handle is closed (then removes it). */
    public static MDC.MDCCloseable orderId(long orderId) {
        return MDC.putCloseable(ORDER_ID, Long.toString(orderId));
    }

    /** Runs {@code work} with {@code order.id} set. */
    public static <T extends @Nullable Object> T withOrderId(long orderId, Supplier<T> work) {
        try (MDC.MDCCloseable ignored = orderId(orderId)) {
            return work.get();
        }
    }

    /** Runs {@code work} with {@code order.id} set. */
    public static void withOrderId(long orderId, Runnable work) {
        try (MDC.MDCCloseable ignored = orderId(orderId)) {
            work.run();
        }
    }

    /** Sets {@code user.id} until the returned handle is closed (then removes it). */
    public static MDC.MDCCloseable userId(String userId) {
        return MDC.putCloseable(USER_ID, userId);
    }
}
