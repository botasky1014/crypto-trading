package com.cryptotrading.audit.model.dto;

import java.time.Instant;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * One audit record (design.md 5.9.2) as returned by the queries; {@code before} / {@code after} are the masked JSON
 * snapshots as recorded. {@code partition} / {@code seq} locate it in its hash chain.
 */
public record AuditLogView(
        UUID eventId,
        Instant occurredAt,
        String service,
        String action,
        String resourceType,
        String resourceId,
        String actorType,
        String actorId,
        @Nullable String onBehalfOf,
        @Nullable String clientIp,
        @Nullable String userAgent,
        @Nullable String traceId,
        String result,
        @Nullable String errorCode,
        @Nullable String before,
        @Nullable String after,
        @Nullable String reason,
        int partition,
        long seq) {}
