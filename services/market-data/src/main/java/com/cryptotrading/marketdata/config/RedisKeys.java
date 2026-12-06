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
    /** Reference price 24 hours before the last trade (P3-T07). */
    public static final String LAST_OPEN_24H = "open24h";

    public static final String LAST_CHANGE_24H = "change24h";
    /** Percent, 4 decimals. */
    public static final String LAST_CHANGE_PERCENT_24H = "changePercent24h";

    /** {@code md:bars:last-ts:{symbol}} (String, ISO-8601): start of the last minute bar sent (backfill, P3-T07). */
    public static final String BARS_LAST_TS_PREFIX = "md:bars:last-ts:";

    /**
     * {@code md:book:{symbol}:bids} / {@code :asks} (ZSet, no TTL): best levels of the order book, score = price,
     * member = {@code <price>:<size>} (exact decimals; the score only orders them).
     */
    public static final String BOOK_PREFIX = "md:book:";

    private RedisKeys() {}

    public static String barsLastTs(String symbol) {
        return BARS_LAST_TS_PREFIX + symbol;
    }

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
