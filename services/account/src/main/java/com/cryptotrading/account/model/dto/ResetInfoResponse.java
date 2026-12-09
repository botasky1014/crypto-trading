package com.cryptotrading.account.model.dto;

import java.time.Instant;
import org.jspecify.annotations.Nullable;

/**
 * {@code GET /api/me/reset}: the latest reset of the user and when the next one is allowed.
 *
 * @param latest null when the user never reset
 * @param nextAvailableAt null when a reset is allowed now
 */
public record ResetInfoResponse(
        @Nullable ResetResponse latest, @Nullable Instant nextAvailableAt) {}
