package com.cryptotrading.ledger.model.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.math.BigDecimal;

/**
 * {@code POST /internal/freezes} (design.md 5.3.2): freeze {@code amount} of {@code asset} of the user for the order.
 * A missing field is rejected by validation (400) before the values are used.
 */
public record FreezeRequest(
        @NotNull @Positive Long orderId,
        @NotBlank String userId,
        @NotBlank String asset,
        @NotNull @Positive BigDecimal amount) {}
