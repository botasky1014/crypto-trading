package com.cryptotrading.common.audit;

import java.util.Optional;
import java.util.function.Supplier;

/**
 * Who an operation is done by or for, when the request's token does not say it (design.md 5.9.3, P6-T02).
 *
 * <ul>
 *   <li>{@link #runAsSystem}: scheduled jobs, Kafka listeners and other system work declare their actor, e.g.
 *       {@code system:ledger-reconcile}. Without it, work outside a request is recorded as {@code
 *       system:<spring.application.name>}.
 *   <li>{@link #runOnBehalfOf}: the user an operation is done for (strategy orders, reset sell orders).
 * </ul>
 *
 * <p>Both apply to the current thread for the duration of the task (scoped values) and can be nested.
 */
public final class AuditContext {

    /** Prefix of every system actor id. */
    public static final String SYSTEM_PREFIX = "system:";

    private static final ScopedValue<String> SYSTEM_ACTOR = ScopedValue.newInstance();
    private static final ScopedValue<String> ON_BEHALF_OF = ScopedValue.newInstance();

    private AuditContext() {}

    /** Runs the task with {@code actorId} ({@code system:<name>}) as the actor of its audit records. */
    public static void runAsSystem(String actorId, Runnable task) {
        ScopedValue.where(SYSTEM_ACTOR, systemActor(actorId)).run(task);
    }

    /** Like {@link #runAsSystem(String, Runnable)}, returning the task's result. */
    public static <T> T callAsSystem(String actorId, Supplier<T> task) {
        return ScopedValue.where(SYSTEM_ACTOR, systemActor(actorId)).call(task::get);
    }

    /** Runs the task with {@code userId} (Keycloak {@code sub}) as {@code onBehalfOf} of its audit records. */
    public static void runOnBehalfOf(String userId, Runnable task) {
        ScopedValue.where(ON_BEHALF_OF, requireText(userId, "userId")).run(task);
    }

    /** Like {@link #runOnBehalfOf(String, Runnable)}, returning the task's result. */
    public static <T> T callOnBehalfOf(String userId, Supplier<T> task) {
        return ScopedValue.where(ON_BEHALF_OF, requireText(userId, "userId")).call(task::get);
    }

    /** The system actor declared for the current thread. */
    public static Optional<String> systemActor() {
        return SYSTEM_ACTOR.isBound() ? Optional.of(SYSTEM_ACTOR.get()) : Optional.empty();
    }

    /** The user the current thread works for. */
    public static Optional<String> onBehalfOf() {
        return ON_BEHALF_OF.isBound() ? Optional.of(ON_BEHALF_OF.get()) : Optional.empty();
    }

    private static String systemActor(String actorId) {
        requireText(actorId, "actorId");
        if (!actorId.startsWith(SYSTEM_PREFIX) || actorId.length() == SYSTEM_PREFIX.length()) {
            throw new IllegalArgumentException("A system actor is named system:<task>, got " + actorId);
        }
        return actorId;
    }

    private static String requireText(String value, String name) {
        if (value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return value;
    }
}
