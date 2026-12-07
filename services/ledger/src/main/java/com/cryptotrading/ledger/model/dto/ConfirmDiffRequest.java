package com.cryptotrading.ledger.model.dto;

import jakarta.validation.constraints.NotBlank;

/** Body of {@code POST /api/admin/reconcile-diffs/{id}/confirm}: why the admin books the difference. */
public record ConfirmDiffRequest(@NotBlank String reason) {}
