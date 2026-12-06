package com.cryptotrading.alpacamock.model.dto;

import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * {@code POST /admin/orderbooks}: replaces the order book of one pair, as a snapshot from the market would.
 * Sent to subscribers and matched against open orders, like replayed data.
 */
public record SetOrderbookRequest(
        @Nullable String symbol,
        @Nullable List<PriceLevelDto> bids,
        @Nullable List<PriceLevelDto> asks) {}
