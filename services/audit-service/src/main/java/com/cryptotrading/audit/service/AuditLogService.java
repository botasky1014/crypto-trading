package com.cryptotrading.audit.service;

import com.cryptotrading.events.audit.AuditEvent;

/** Appends audit events to their hash chain (design.md 5.9.4). */
public interface AuditLogService {

    /**
     * Stores the event at the end of the chain of {@code partition} (the Kafka partition it came from).
     *
     * @return false when the event was already stored (redelivery, dedupe on eventId)
     */
    boolean append(int partition, AuditEvent event);
}
