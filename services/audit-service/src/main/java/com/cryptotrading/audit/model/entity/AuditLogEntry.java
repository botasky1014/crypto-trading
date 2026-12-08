package com.cryptotrading.audit.model.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import java.time.Instant;
import java.util.UUID;
import lombok.Getter;
import lombok.Setter;
import org.jspecify.annotations.Nullable;

/**
 * Row of {@code audit_log} (append-only; no audit columns or version, like other immutable logs). {@code partition}
 * and {@code seq} place it in the hash chain of a Kafka partition.
 */
@Getter
@Setter
@TableName("audit_log")
public class AuditLogEntry {

    private int partition;
    private long seq;
    private @Nullable String prevHash;
    private @Nullable String hash;
    private @Nullable UUID eventId;
    private @Nullable Instant occurredAt;
    private @Nullable Instant recordedAt;
    private @Nullable String service;
    private @Nullable String action;
    private @Nullable String resourceType;
    private @Nullable String resourceId;
    private @Nullable String actorType;
    private @Nullable String actorId;
    private @Nullable String onBehalfOf;
    private @Nullable String clientIp;
    private @Nullable String userAgent;
    private @Nullable String traceId;
    private @Nullable String result;
    private @Nullable String errorCode;
    private @Nullable String before;
    private @Nullable String after;
    private @Nullable String reason;
}
