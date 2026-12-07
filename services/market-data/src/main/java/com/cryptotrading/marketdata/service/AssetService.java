package com.cryptotrading.marketdata.service;

import com.cryptotrading.marketdata.model.dto.AssetResponse;
import com.cryptotrading.marketdata.model.dto.AssetSyncResult;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

/** Tradable assets and their precision rules (design.md 2.1). */
public interface AssetService {

    /** Rules of the default trading pairs ({@code market-data.subscriptions}), in that order; unknown pairs are left out. */
    List<AssetResponse> listSubscribed();

    /** Rules of one pair in Alpaca format ({@code BTC/USD}), from the cache. */
    Optional<AssetResponse> find(String symbol);

    /**
     * Fetches Alpaca's assets and stores the USD pairs: new pairs are inserted, changed rules updated, pairs
     * Alpaca no longer lists as active and tradable become INACTIVE. Changed pairs are then invalidated in
     * every instance's cache. Callers make sure only one instance syncs at a time (ShedLock).
     */
    AssetSyncResult syncFromAlpaca();

    /**
     * Writes every pair's rules from the database to Redis {@code md:assets} (read by risk, P5-T01). Also done by
     * {@link #syncFromAlpaca()} before it invalidates the changed pairs.
     */
    void publishAll();

    /** Drops pairs from this instance's local cache (another instance changed them). */
    void evictLocal(Collection<String> symbols);
}
