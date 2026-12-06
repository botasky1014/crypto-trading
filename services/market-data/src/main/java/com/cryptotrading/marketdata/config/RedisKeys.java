package com.cryptotrading.marketdata.config;

/** Redis keys and channels of market-data (design.md 6.3). */
public final class RedisKeys {

    /** {@code md:asset:{symbol}} (String, JSON of AssetResponse, with TTL): shared asset cache. */
    public static final String ASSET_PREFIX = "md:asset:";

    /**
     * Pub/Sub channel: comma-separated symbols whose precision rules changed. Every instance evicts them
     * from its local cache.
     */
    public static final String ASSET_INVALIDATE_CHANNEL = "md:assets:invalidate";

    private RedisKeys() {}

    public static String asset(String symbol) {
        return ASSET_PREFIX + symbol;
    }
}
