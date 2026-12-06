package com.cryptotrading.marketdata.service;

import com.cryptotrading.marketdata.model.dto.MarketSnapshotResponse;

/** Latest state of a pair from Redis (design.md 7.1 {@code /api/market/{symbol}/snapshot}). */
public interface MarketSnapshotService {

    /** The snapshot of the pair {@code pathSymbol}, in path format such as {@code BTC-USD}. */
    MarketSnapshotResponse snapshot(String pathSymbol);
}
