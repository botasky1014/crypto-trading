package com.cryptotrading.risk.client;

import com.cryptotrading.events.Topics;
import com.cryptotrading.events.audit.AuditEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;

/**
 * Sends audit records of risk straight to {@code audit.events} (P6-T05, decided 2026-12-09): risk has no database,
 * so there is no outbox. The idempotent producer retries until its delivery timeout; a record that still cannot be
 * sent is logged as an error and lost.
 */
@Component
public class AuditEventPublisher {

    private static final Logger log = LoggerFactory.getLogger(AuditEventPublisher.class);

    private final KafkaTemplate<String, Object> kafka;

    public AuditEventPublisher(KafkaTemplate<String, Object> kafka) {
        this.kafka = kafka;
    }

    /** Asynchronous: returns at once, the result is only logged. */
    public void publish(AuditEvent event) {
        String key = event.getResourceType() + ":" + event.getResourceId();
        try {
            // The outcome is only logged; nobody waits for it.
            var _ = kafka.send(Topics.AUDIT_EVENTS, key, event).whenComplete((_, error) -> {
                if (error != null) {
                    log.error("Audit record {} {} not sent: {}", event.getAction(), key, error.toString());
                } else {
                    log.info("Audit record {} {} sent", event.getAction(), key);
                }
            });
        } catch (RuntimeException e) {
            log.error("Audit record {} {} not sent: {}", event.getAction(), key, e.toString());
        }
    }
}
