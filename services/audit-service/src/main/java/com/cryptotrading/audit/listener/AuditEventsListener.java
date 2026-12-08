package com.cryptotrading.audit.listener;

import com.cryptotrading.audit.service.AuditLogService;
import com.cryptotrading.events.Topics;
import com.cryptotrading.events.audit.AuditEvent;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/**
 * audit.events of every service (design.md 5.9.4). Consumer group {@code audit-service} (common-kafka default), so
 * the instances share the 6 partitions; the record's partition selects its hash chain. Failures are retried and then
 * go to {@code audit.events.DLT}.
 */
@Component
public class AuditEventsListener {

    private final AuditLogService auditLog;

    public AuditEventsListener(AuditLogService auditLog) {
        this.auditLog = auditLog;
    }

    @KafkaListener(topics = Topics.AUDIT_EVENTS)
    public void onAuditEvent(ConsumerRecord<String, AuditEvent> record) {
        auditLog.append(record.partition(), record.value());
    }
}
