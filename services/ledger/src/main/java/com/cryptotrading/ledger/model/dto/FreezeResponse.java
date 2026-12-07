package com.cryptotrading.ledger.model.dto;

import java.math.BigDecimal;

/**
 * The order's freeze.
 *
 * @param created {@code false} when the same freeze already existed (repeated request; nothing changed)
 */
public record FreezeResponse(long orderId, String userId, String asset, BigDecimal amount, boolean created) {}
