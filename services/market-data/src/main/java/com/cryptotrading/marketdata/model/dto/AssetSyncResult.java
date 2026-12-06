package com.cryptotrading.marketdata.model.dto;

import java.util.List;

/**
 * Outcome of one asset sync from Alpaca.
 *
 * @param received USD pairs with complete precision rules in Alpaca's answer
 * @param changedSymbols pairs inserted, updated or deactivated (their caches were invalidated)
 */
public record AssetSyncResult(int received, int inserted, int updated, int deactivated, List<String> changedSymbols) {}
