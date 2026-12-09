package com.cryptotrading.common.audit;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Records an audit event for every call of the method (design.md 5.9, P6-T02). Only on methods of {@code
 * service.impl} (ArchUnit), and the method must run in a transaction ({@code @Transactional} on it or on its
 * caller): otherwise the call fails before the method runs.
 *
 * <ul>
 *   <li>Success: the {@code before} snapshot is taken before the method, the {@code after} snapshot after it, and
 *       the {@code SUCCESS} record is written to {@code audit_outbox} in the same transaction. A rollback removes it,
 *       and a failed write rolls the business change back.
 *   <li>Exception: the business transaction rolls back as usual and a {@code FAILURE} record (or {@code DENIED} for
 *       Spring Security's {@code AccessDeniedException}) is written in a separate transaction, with the {@code
 *       before} snapshot and the error code ({@code BusinessException}'s code, otherwise {@code INTERNAL_ERROR}).
 *   <li>Handled failure: when {@link #failedWhen()} is true after the call, the record is {@code FAILURE} with the
 *       {@link #errorCode()}, still written in the business transaction (for outcomes that are stored, not thrown,
 *       such as an order rejected locally; P6-T04).
 * </ul>
 *
 * <p>The expressions are SpEL over the method's parameters by name ({@code #orderId}, {@code #request.userId}) and
 * the return value {@code #result} (null before the method has returned and on failure). Use the safe navigation
 * operator for {@code #result}: {@code #result?.id}.
 *
 * <pre>{@code
 * @Transactional
 * @Audited(action = "ORDER_CANCEL", resourceType = "ORDER", resourceId = "#orderId")
 * public OrderView cancel(long orderId) { ... }
 * }</pre>
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface Audited {

    /** Action code of design.md 5.9.1, e.g. {@code ORDER_CREATE}. */
    String action();

    /** Resource type, e.g. {@code ORDER}; also selects the {@link AuditSnapshotProvider}. */
    String resourceType();

    /**
     * SpEL for the resource id. Evaluated before the method (for the {@code before} snapshot; {@code #result} is null
     * then) and again after it. When it is still null after a successful call the call fails (and rolls back); a
     * failure record without an id uses {@code "-"}.
     */
    String resourceId();

    /**
     * SpEL for the user the operation is done for (strategy orders, reset sell orders); empty or null for none.
     * Overrides {@link AuditContext#runOnBehalfOf}.
     */
    String onBehalfOf() default "";

    /** SpEL for the operator's remark (required by design.md for admin adjustments and fund grants). */
    String reason() default "";

    /**
     * SpEL evaluated after a successful call ({@code #result} available): when true the record is {@code FAILURE}
     * instead of {@code SUCCESS}, written in the business transaction, which commits as usual. Empty: never.
     */
    String failedWhen() default "";

    /**
     * SpEL for the error code of a {@link #failedWhen()} failure, e.g. {@code #reason}; empty or null gives {@code
     * FAILED}.
     */
    String errorCode() default "";
}
