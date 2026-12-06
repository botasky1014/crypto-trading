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

    /**
     * {@code md:book:{symbol}:bids} / {@code :asks} (ZSet, no TTL): best levels of the order book, score = price,
     * member = {@code <price>:<size>} (exact decimals; the score only orders them).
     */
    public static final String BOOK_PREFIX = "md:book:";

    private RedisKeys() {}

    public static String bookBids(String symbol) {
        return BOOK_PREFIX + symbol + ":bids";
    }

    public static String bookAsks(String symbol) {
        return BOOK_PREFIX + symbol + ":asks";
    }

    public static String last(String symbol) {
        return LAST_PREFIX + symbol;
    }

    public static String asset(String symbol) {
        return ASSET_PREFIX + symbol;
    }
}
