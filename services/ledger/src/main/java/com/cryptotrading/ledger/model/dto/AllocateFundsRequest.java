package com.cryptotrading.ledger.model.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.math.BigDecimal;

/**
 * Body of {@code POST /api/admin/users/{id}/funds} (design.md 5.1.1 step 4): USD to allocate from PLATFORM.
 *
 * @param amount USD, positive, at most 18 decimal places
 * @param reason why the admin allocates it; required
 */
public record AllocateFundsRequest(
        @NotNull @Positive BigDecimal amount, @NotBlank String reason) {}
