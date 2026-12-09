package com.cryptotrading.api.ledger;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * {@code POST /internal/accounts/{userId}/reset} (design.md 5.1.2, P6-T07).
 *
 * @param resetId account's id of the reset; the reference of its entries, so a repeated call changes nothing
 */
public record ResetAccountRequest(@NotBlank @Size(max = 64) String resetId) {}
