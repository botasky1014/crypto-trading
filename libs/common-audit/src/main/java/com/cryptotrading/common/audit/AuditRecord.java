package com.cryptotrading.common.audit;

import org.jspecify.annotations.Nullable;

/** What one audit record says, before it becomes an {@code AuditEvent}. */
record AuditRecord(
        String action,
        String resourceType,
        String resourceId,
        AuditActor actor,
        @Nullable String onBehalfOf,
        AuditRequestInfo request,
        AuditResult result,
        @Nullable String errorCode,
        @Nullable String before,
        @Nullable String after,
        @Nullable String reason) {}
