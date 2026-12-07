package com.cryptotrading.api.ledger;

import java.math.BigDecimal;

/** One balance of an account. */
public record BalanceResponse(String asset, BigDecimal available, BigDecimal frozen) {}
