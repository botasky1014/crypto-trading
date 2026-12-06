package com.cryptotrading.alpacamock.model.dto;

import java.math.BigDecimal;
import java.time.Instant;

/** One-minute bar of the market data API. */
public record BarDto(
        Instant t, BigDecimal o, BigDecimal h, BigDecimal l, BigDecimal c, BigDecimal v, long n, BigDecimal vw) {}
