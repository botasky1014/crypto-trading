package com.cryptotrading.marketdata.model.dto;

import java.math.BigDecimal;

/** One order book level. */
public record PriceLevelResponse(BigDecimal price, BigDecimal size) {}
