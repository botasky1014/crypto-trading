package com.cryptotrading.api.order;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * A system order of a user (design.md 5.1.2). The order fields are those of {@code POST /api/orders}.
 *
 * @param source RESET (an account reset) or STRATEGY (a strategy's signal, P7-T09)
 * @param idempotencyKey chosen by the caller, the same for retries and status polls of one order (a strategy uses
 *     the signal id)
 */
public record SystemOrderRequest(
        @NotBlank @Size(max = 64) String userId,
        @NotNull UUID idempotencyKey,
        @NotNull @Pattern(regexp = "RESET|STRATEGY") String source,
        @NotBlank String symbol,
        @NotNull @Pattern(regexp = "BUY|SELL") String side,
        @NotNull @Pattern(regexp = "MARKET|LIMIT") String type,
        @NotNull @Pattern(regexp = "GTC|IOC") String tif,
        @Nullable @Positive BigDecimal qty,
        @Nullable @Positive BigDecimal notional,
        @Nullable @Positive BigDecimal limitPrice) {}
