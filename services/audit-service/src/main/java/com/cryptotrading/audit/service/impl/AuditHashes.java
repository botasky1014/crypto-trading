package com.cryptotrading.audit.service.impl;

import com.cryptotrading.audit.model.entity.AuditLogEntry;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.json.JsonMapper;

/**
 * The hash of a chain link (design.md 5.9.4): {@code SHA-256(prev_hash + canonical content)}, lower-case hex.
 *
 * <p>Canonical content: a JSON object with the stored columns in this fixed order, nulls included, times as ISO-8601
 * UTC ({@link Instant#toString} of the stored microsecond value): partition, seq, eventId, occurredAt, recordedAt, service,
 * action, resourceType, resourceId, actorType, actorId, onBehalfOf, clientIp, userAgent, traceId, result,
 * errorCode, before, after, reason. Changing a column, moving a record to another position, or removing one breaks
 * the chain. Never change this format: the stored hashes depend on it.
 */
final class AuditHashes {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final HexFormat HEX = HexFormat.of();

    private AuditHashes() {}

    static String hash(String prevHash, AuditLogEntry entry) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update(prevHash.getBytes(StandardCharsets.UTF_8));
            digest.update(canonical(entry).getBytes(StandardCharsets.UTF_8));
            return HEX.formatHex(digest.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }

    static String canonical(AuditLogEntry entry) {
        Map<String, @Nullable Object> content = new LinkedHashMap<>();
        content.put("partition", entry.getPartition());
        content.put("seq", entry.getSeq());
        content.put(
                "eventId",
                entry.getEventId() == null ? null : entry.getEventId().toString());
        content.put("occurredAt", text(entry.getOccurredAt()));
        content.put("recordedAt", text(entry.getRecordedAt()));
        content.put("service", entry.getService());
        content.put("action", entry.getAction());
        content.put("resourceType", entry.getResourceType());
        content.put("resourceId", entry.getResourceId());
        content.put("actorType", entry.getActorType());
        content.put("actorId", entry.getActorId());
        content.put("onBehalfOf", entry.getOnBehalfOf());
        content.put("clientIp", entry.getClientIp());
        content.put("userAgent", entry.getUserAgent());
        content.put("traceId", entry.getTraceId());
        content.put("result", entry.getResult());
        content.put("errorCode", entry.getErrorCode());
        content.put("before", entry.getBefore());
        content.put("after", entry.getAfter());
        content.put("reason", entry.getReason());
        return JSON.writeValueAsString(content);
    }

    private static @Nullable String text(@Nullable Instant instant) {
        return instant == null ? null : instant.toString();
    }
}
