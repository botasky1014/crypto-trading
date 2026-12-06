package com.cryptotrading.alpacamock.model.dto;

import java.math.BigDecimal;

/** One order book level of the market data API: price {@code p} and size {@code s} as JSON numbers. */
public record PriceLevelDto(BigDecimal p, BigDecimal s) {}
