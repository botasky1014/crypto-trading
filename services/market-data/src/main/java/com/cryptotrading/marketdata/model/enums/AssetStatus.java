package com.cryptotrading.marketdata.model.enums;

/** Whether a trading pair can be traded (column {@code asset_meta.status}). */
public enum AssetStatus {
    /** Alpaca lists it as active and tradable. */
    ACTIVE,
    /** Not tradable, or no longer listed by Alpaca. */
    INACTIVE
}
