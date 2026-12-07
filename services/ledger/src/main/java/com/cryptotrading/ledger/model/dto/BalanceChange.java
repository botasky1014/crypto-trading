package com.cryptotrading.ledger.model.dto;

import java.math.BigDecimal;

/** A balance after a posting, with what the posting changed. */
public record BalanceChange(
        String userId,
        String asset,
        BigDecimal available,
        BigDecimal frozen,
        BigDecimal availableDelta,
        BigDecimal frozenDelta,
        long version) {}
