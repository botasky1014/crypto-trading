package com.cryptotrading.account.model.dto;

import java.math.BigDecimal;

/** What a reset needs to know to sell a pair (market-data's asset rules). */
public record AssetSellRules(String symbol, BigDecimal minOrderSize, BigDecimal qtyIncrement) {}
