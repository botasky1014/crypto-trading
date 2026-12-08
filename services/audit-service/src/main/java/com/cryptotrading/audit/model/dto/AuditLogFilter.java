package com.cryptotrading.audit.model.dto;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * Filters of the admin search ({@code GET /api/admin/audit-logs}); every one is optional, time range on {@code
 * occurredAt} ({@code from} inclusive, {@code to} exclusive).
 */
public record AuditLogFilter(
        @Nullable String actorId,
        @Nullable String action,
        @Nullable String resourceType,
        @Nullable String resourceId,
        @Nullable String result,
        @Nullable Instant from,
        @Nullable Instant to) {

    /**
     * The filters as text, the resource id of the {@code AUDIT_QUERY} record: {@code actorId=u-1;action=ORDER_CREATE},
     * or {@code all} without filters.
     */
    public String describe() {
        List<String> parts = new ArrayList<>();
        add(parts, "actorId", actorId);
        add(parts, "action", action);
        add(parts, "resourceType", resourceType);
        add(parts, "resourceId", resourceId);
        add(parts, "result", result);
        add(parts, "from", from == null ? null : from.toString());
        add(parts, "to", to == null ? null : to.toString());
        return parts.isEmpty() ? "all" : String.join(";", parts);
    }

    private static void add(List<String> parts, String name, @Nullable String value) {
        if (value != null && !value.isBlank()) {
            parts.add(name + "=" + value);
        }
    }
}
