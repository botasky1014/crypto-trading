package com.cryptotrading.audit.converter;

import com.cryptotrading.audit.model.dto.AuditLogView;
import com.cryptotrading.audit.model.entity.AuditLogEntry;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/** {@code audit_log} rows to the API view; the NOT NULL columns are always set. */
public final class AuditLogConverter {

    private AuditLogConverter() {}

    public static AuditLogView toView(AuditLogEntry entry) {
        return new AuditLogView(
                required(entry.getEventId(), "event_id"),
                required(entry.getOccurredAt(), "occurred_at"),
                required(entry.getService(), "service"),
                required(entry.getAction(), "action"),
                required(entry.getResourceType(), "resource_type"),
                required(entry.getResourceId(), "resource_id"),
                required(entry.getActorType(), "actor_type"),
                required(entry.getActorId(), "actor_id"),
                entry.getOnBehalfOf(),
                entry.getClientIp(),
                entry.getUserAgent(),
                entry.getTraceId(),
                required(entry.getResult(), "result"),
                entry.getErrorCode(),
                entry.getBefore(),
                entry.getAfter(),
                entry.getReason(),
                entry.getPartition(),
                entry.getSeq());
    }

    private static <T> T required(@Nullable T value, String column) {
        return Objects.requireNonNull(value, column);
    }
}
