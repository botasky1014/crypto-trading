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
        String name = "strategy-signal:" + instanceId + ":" + triggeredAt + ":" + action;
        return UUID.nameUUIDFromBytes(name.getBytes(StandardCharsets.UTF_8)).toString();
    }
}
