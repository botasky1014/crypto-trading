package com.cryptotrading.audit;

import com.cryptotrading.events.audit.AuditEvent;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

/** Audit events as services send them. */
public final class AuditEvents {

    private AuditEvents() {}

    public static AuditEvent.Builder event(String actorId) {
        return AuditEvent.newBuilder()
                .setEventId(UUID.randomUUID())
                .setOccurredAt(Instant.now().truncatedTo(ChronoUnit.MICROS))
                .setProducer("order")
                .setService("order")
                .setAction("ORDER_CREATE")
                .setResourceType("ORDER")
                .setResourceId(Long.toString(System.nanoTime()))
                .setActorType("USER")
                .setActorId(actorId)
                .setResult("SUCCESS")
                .setAfter("{\"status\":\"NEW\"}");
    }

    public static AuditEvent of(String actorId) {
        return event(actorId).build();
    }
}
