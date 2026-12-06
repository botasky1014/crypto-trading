package com.cryptotrading.common.kafka;

import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.OptionalLong;
import org.apache.kafka.common.header.Header;
import org.apache.kafka.common.header.Headers;
import org.jspecify.annotations.Nullable;

/**
 * Message headers shared by producers and consumers (design.md 5.2.2, 6.2). Values are UTF-8 text, so
 * they are readable in Kafka UI.
 *
 * <ul>
 *   <li>{@value #LEADER_EPOCH}: fencing epoch of the Leader that sent the message; consumers drop messages
 *       whose epoch is lower than the highest one they have seen.
 *   <li>{@value #BACKFILL}: {@code true} on messages re-sent to fill a gap (e.g. missing minute bars).
 *   <li>{@value #TRACEPARENT}: W3C trace context. Written and read by Spring Kafka's observation support
 *       (enabled by common-kafka) once tracing is on the classpath (P8); exposed here for logging.
 * </ul>
 */
public final class EventHeaders {

    public static final String LEADER_EPOCH = "x-leader-epoch";
    public static final String BACKFILL = "x-backfill";
    public static final String TRACEPARENT = "traceparent";

    private EventHeaders() {}

    public static void setLeaderEpoch(Headers headers, long epoch) {
        put(headers, LEADER_EPOCH, Long.toString(epoch));
    }

    /** The Leader epoch, empty when the header is missing or not a number. */
    public static OptionalLong leaderEpoch(Headers headers) {
        String value = text(headers, LEADER_EPOCH);
        if (value == null) {
            return OptionalLong.empty();
        }
        try {
            return OptionalLong.of(Long.parseLong(value.strip()));
        } catch (NumberFormatException e) {
            return OptionalLong.empty();
        }
    }

    public static void markBackfill(Headers headers) {
        put(headers, BACKFILL, "true");
    }

    public static boolean isBackfill(Headers headers) {
        return "true".equalsIgnoreCase(text(headers, BACKFILL));
    }

    public static Optional<String> traceParent(Headers headers) {
        return Optional.ofNullable(text(headers, TRACEPARENT));
    }

    private static void put(Headers headers, String key, String value) {
        headers.remove(key);
        headers.add(key, value.getBytes(StandardCharsets.UTF_8));
    }

    private static @Nullable String text(Headers headers, String key) {
        Header header = headers.lastHeader(key);
        if (header == null || header.value() == null) {
            return null;
        }
        return new String(header.value(), StandardCharsets.UTF_8);
    }
}
