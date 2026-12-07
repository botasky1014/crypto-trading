package com.cryptotrading.order.model.dto;

import java.math.BigDecimal;

/** What to freeze for an order (design.md 5.4.3): {@code amount} of {@code asset}. */
public record FreezeAmount(String asset, BigDecimal amount) {}
