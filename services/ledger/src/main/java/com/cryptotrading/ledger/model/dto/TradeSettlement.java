package com.cryptotrading.ledger.model.dto;

import com.cryptotrading.ledger.model.enums.TradeSide;
import java.math.BigDecimal;

/**
 * One fill of an order (design.md 5.4.4): this fill's quantity and price, not the cumulative ones.
 *
 * @param baseAsset e.g. BTC of BTC/USD
 * @param quoteAsset e.g. USD of BTC/USD
 */
public record TradeSettlement(
        long orderId,
        String userId,
        TradeSide side,
        String baseAsset,
        String quoteAsset,
        BigDecimal qty,
        BigDecimal price) {}
