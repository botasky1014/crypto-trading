package com.cryptotrading.strategy.strategy;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.UUID;

/**
 * Signal ids (design.md 5.7.2): a name-based UUID of instance id + trigger time + action. The same decision taken
 * again (replayed bars after a takeover, a former owner that has not stopped yet) gets the same id; it is also the
 * order's Idempotency-Key (P7-T09), which order puts on the order's events.
 */
public final class SignalIds {

    private SignalIds() {}

    public static String of(long instanceId, Instant triggeredAt, String action) {
        return of(instanceId, triggeredAt + ":" + action);
    }

    /** The id of a decision identified by a key of the instance's own (P7-T08). */
    public static String of(long instanceId, String key) {
        String name = "strategy-signal:" + instanceId + ":" + key;
        return UUID.nameUUIDFromBytes(name.getBytes(StandardCharsets.UTF_8)).toString();
    }
}
