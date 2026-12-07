package com.cryptotrading.ledger.model.dto;

import java.math.BigDecimal;

/** One balance of an account. */
public record BalanceResponse(String asset, BigDecimal available, BigDecimal frozen) {}
