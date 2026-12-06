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

    /** {@code md:last:{symbol}} (Hash, no TTL): last trade price ({@value #LAST_PRICE}) and its time ({@value #LAST_TIME}). */
    public static final String LAST_PREFIX = "md:last:";

    public static final String LAST_PRICE = "price";
    public static final String LAST_TIME = "time";

    private RedisKeys() {}

    public static String last(String symbol) {
        return LAST_PREFIX + symbol;
    }

    public static String asset(String symbol) {
        return ASSET_PREFIX + symbol;
    }
}
