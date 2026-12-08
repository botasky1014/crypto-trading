package com.cryptotrading.order.model.dto;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * One execution of an order. {@code recovered} marks a fill recorded from Alpaca's cumulative fill because no trade
 * update arrived for it (one fill for the difference, design.md 5.3.5).
 */
public record OrderFillResponse(BigDecimal qty, BigDecimal price, Instant filledAt, boolean recovered) {}
