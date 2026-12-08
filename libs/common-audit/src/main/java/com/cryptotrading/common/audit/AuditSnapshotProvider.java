package com.cryptotrading.common.audit;

import org.jspecify.annotations.Nullable;

/**
 * Reads the current state of one kind of resource for the {@code before} / {@code after} snapshots of {@link
 * Audited} methods (design.md 5.9.3). A bean per resource type; resource types without a provider get no
 * snapshots.
 *
 * <p>Called inside the business transaction: {@code before} sees the state before the method, {@code after} the
 * state with the method's changes. The result is written as JSON with secrets left out (see {@link AuditMasked});
 * return an entity, a DTO or a map, not a JSON string.
 */
public interface AuditSnapshotProvider {

    /** The {@link Audited#resourceType()} this provider serves. */
    String resourceType();

    /** The resource's current state, or null when it does not exist. */
    @Nullable
    Object snapshot(String resourceId);
}
