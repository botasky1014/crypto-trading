package com.cryptotrading.risk.config;

/** Redis keys read and written by risk (design.md 6.3). The md:* keys are written by market-data. */
public final class RedisKeys {

    /** {@code md:assets} (Hash): field = symbol, value = JSON of the pair's rules (market-data, P5-T01). */
    public static final String ASSETS = "md:assets";

    /** Pub/Sub channel of market-data: comma-separated symbols whose rules changed. */
    public static final String ASSET_INVALIDATE_CHANNEL = "md:assets:invalidate";

    /** {@code md:last:{symbol}} (Hash): field {@value #LAST_PRICE} is the last trade price. */
    public static final String LAST_PREFIX = "md:last:";

    public static final String LAST_PRICE = "price";

    /** {@code md:book:{symbol}:bids} / {@code :asks} (ZSet, score = price, member = {@code <price>:<size>}). */
    public static final String BOOK_PREFIX = "md:book:";

    /** {@code risk:cnt:{userId}:{minute}} (String, TTL 2 minutes): orders of a user in one epoch minute (R05). */
    public static final String ORDER_COUNT_PREFIX = "risk:cnt:";

    private RedisKeys() {}

    public static String last(String symbol) {
        return LAST_PREFIX + symbol;
    }

    public static String bookBids(String symbol) {
        return BOOK_PREFIX + symbol + ":bids";
    }

    public static String bookAsks(String symbol) {
        return BOOK_PREFIX + symbol + ":asks";
    }

    public static String orderCount(String userId, long epochMinute) {
        return ORDER_COUNT_PREFIX + userId + ":" + epochMinute;
    }
}
