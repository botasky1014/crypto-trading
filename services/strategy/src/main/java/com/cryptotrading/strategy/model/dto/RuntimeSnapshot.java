package com.cryptotrading.strategy.model.dto;

import java.time.Instant;
import org.jspecify.annotations.Nullable;

/**
 * Snapshot of a running instance (Redis {@code strategy:state:{instanceId}}, design.md 6.3).
 *
 * @param owner service instance that holds the instance; only it may write the snapshot
 * @param lastBarStart start of the last bar the instance processed; the catch-up after a takeover reads from here
 * @param state the strategy's own state (JSON), restored by its logic
 */
public record RuntimeSnapshot(String owner, @Nullable Instant lastBarStart, String state, Instant updatedAt) {}
