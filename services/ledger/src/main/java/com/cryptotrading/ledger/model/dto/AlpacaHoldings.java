package com.cryptotrading.ledger.model.dto;

import java.math.BigDecimal;
import java.util.Map;

/**
 * What the Alpaca account holds: USD cash and the quantity of every crypto position, by asset (USD, BTC, ...).
 *
 * @param accountId Alpaca account id
 * @param balances asset to quantity, sorted by asset
 */
public record AlpacaHoldings(String accountId, Map<String, BigDecimal> balances) {}
