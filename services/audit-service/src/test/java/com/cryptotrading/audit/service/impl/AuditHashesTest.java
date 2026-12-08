package com.cryptotrading.audit.service.impl;

import static org.assertj.core.api.Assertions.assertThat;

import com.cryptotrading.audit.model.entity.AuditLogEntry;
import com.cryptotrading.audit.model.entity.ChainHead;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.UUID;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

/** The canonical form is fixed: stored hashes depend on it. */
class AuditHashesTest {

    static final String CANONICAL = "{\"partition\":3,\"seq\":7,\"eventId\":\"0b5c3a6e-1f2d-4c8b-9a7e-5d4c3b2a1f0e\","
            + "\"occurredAt\":\"2026-12-08T10:15:30.123456Z\",\"recordedAt\":\"2026-12-08T10:15:31Z\","
            + "\"service\":\"order\",\"action\":\"ORDER_CREATE\",\"resourceType\":\"ORDER\",\"resourceId\":\"42\","
            + "\"actorType\":\"USER\",\"actorId\":\"u-1\",\"onBehalfOf\":null,\"clientIp\":\"203.0.113.7\","
            + "\"userAgent\":null,\"traceId\":null,\"result\":\"SUCCESS\",\"errorCode\":null,\"before\":null,"
            + "\"after\":\"{\\\"status\\\":\\\"NEW\\\"}\",\"reason\":null}";

    @Test
    void canonicalContentHasAFixedOrderAndKeepsNulls() {
        assertThat(AuditHashes.canonical(entry())).isEqualTo(CANONICAL);
    }

    @Test
    void hashIsSha256OfThePreviousHashAndTheContent() throws Exception {
        String prev = ChainHead.GENESIS_HASH;
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        String expected = HexFormat.of().formatHex(digest.digest((prev + CANONICAL).getBytes(StandardCharsets.UTF_8)));

        assertThat(AuditHashes.hash(prev, entry())).isEqualTo(expected).hasSize(64);
    }

    @Test
    void anyChangeChangesTheHash() {
        String hash = AuditHashes.hash(ChainHead.GENESIS_HASH, entry());

        assertThat(AuditHashes.hash("1".repeat(64), entry())).isNotEqualTo(hash);
        assertThat(changed(e -> e.setSeq(8L))).isNotEqualTo(hash);
        assertThat(changed(e -> e.setPartition(4))).isNotEqualTo(hash);
        assertThat(changed(e -> e.setActorId("u-2"))).isNotEqualTo(hash);
        assertThat(changed(e -> e.setAfter(null))).isNotEqualTo(hash);
        assertThat(changed(e -> e.setReason(""))).isNotEqualTo(hash);
        assertThat(changed(e -> e.setOccurredAt(Instant.parse("2026-12-08T10:15:30.123457Z"))))
                .isNotEqualTo(hash);
        // The stored hash columns are not part of the content.
        assertThat(changed(e -> e.setHash("x"))).isEqualTo(hash);
    }

    private static String changed(Consumer<AuditLogEntry> change) {
        AuditLogEntry entry = entry();
        change.accept(entry);
        return AuditHashes.hash(ChainHead.GENESIS_HASH, entry);
    }

    static AuditLogEntry entry() {
        AuditLogEntry entry = new AuditLogEntry();
        entry.setPartition(3);
        entry.setSeq(7L);
        entry.setPrevHash(ChainHead.GENESIS_HASH);
        entry.setEventId(UUID.fromString("0b5c3a6e-1f2d-4c8b-9a7e-5d4c3b2a1f0e"));
        entry.setOccurredAt(Instant.parse("2026-12-08T10:15:30.123456Z"));
        entry.setRecordedAt(Instant.parse("2026-12-08T10:15:31Z"));
        entry.setService("order");
        entry.setAction("ORDER_CREATE");
        entry.setResourceType("ORDER");
        entry.setResourceId("42");
        entry.setActorType("USER");
        entry.setActorId("u-1");
        entry.setClientIp("203.0.113.7");
        entry.setResult("SUCCESS");
        entry.setAfter("{\"status\":\"NEW\"}");
        return entry;
    }
}
