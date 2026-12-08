package com.cryptotrading.common.audit;

import com.cryptotrading.common.kafka.outbox.EventOutbox;
import com.cryptotrading.events.Topics;
import com.cryptotrading.events.audit.AuditEvent;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Writes audit records to table {@code audit_outbox} (design.md 5.9.3); common-audit's outbox dispatcher delivers
 * them to {@code audit.events} with the key {@code resourceType:resourceId}.
 */
final class AuditRecorder {

    private final EventOutbox outbox;
    private final TransactionTemplate separateTransaction;
    private final String application;
    private final Clock clock;

    /**
     * @param separateTransaction {@code REQUIRES_NEW}, for records that must survive the business rollback
     */
    AuditRecorder(EventOutbox outbox, TransactionTemplate separateTransaction, String application, Clock clock) {
        this.outbox = outbox;
        this.separateTransaction = separateTransaction;
        this.application = application;
        this.clock = clock;
    }

    String application() {
        return application;
    }

    /** In the current (business) transaction: committed or rolled back with it. */
    void write(AuditRecord record) {
        AuditEvent event = toEvent(record);
        outbox.publish(Topics.AUDIT_EVENTS, key(record.resourceType(), record.resourceId()), event);
    }

    /** In a transaction of its own, whatever happens to the caller's transaction (FAILURE, DENIED). */
    void writeSeparately(AuditRecord record) {
        separateTransaction.executeWithoutResult(status -> write(record));
    }

    /** Kafka key of {@code audit.events} (design.md 5.9.4). */
    static String key(String resourceType, String resourceId) {
        return resourceType + ":" + resourceId;
    }

    private AuditEvent toEvent(AuditRecord record) {
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        return AuditEvent.newBuilder()
                .setEventId(UUID.randomUUID())
                .setOccurredAt(now)
                .setProducer(application)
                .setService(application)
                .setAction(record.action())
                .setResourceType(record.resourceType())
                .setResourceId(record.resourceId())
                .setActorType(record.actor().type().name())
                .setActorId(record.actor().id())
                .setOnBehalfOf(record.onBehalfOf())
                .setClientIp(record.request().clientIp())
                .setUserAgent(record.request().userAgent())
                .setTraceId(record.request().traceId())
                .setResult(record.result().name())
                .setErrorCode(record.errorCode())
                .setBefore(record.before())
                .setAfter(record.after())
                .setReason(record.reason())
                .build();
    }
}
