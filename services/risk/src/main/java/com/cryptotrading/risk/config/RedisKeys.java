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

    /**
     * {@code pf:summary:{userId}} (Hash, 10 s, written by ledger's portfolio read model, P7-T01 / P7-T02): fields
     * {@value #SUMMARY_INITIAL_FUNDS}, {@value #SUMMARY_EQUITY}, {@value #SUMMARY_REALIZED_PNL_TODAY},
     * {@value #SUMMARY_DAY} (UTC day of that profit), and {@code value:<ASSET>} per held asset.
     */
    public static final String SUMMARY_PREFIX = "pf:summary:";

    public static final String SUMMARY_INITIAL_FUNDS = "initialFunds";
    public static final String SUMMARY_EQUITY = "equity";
    public static final String SUMMARY_REALIZED_PNL_TODAY = "realizedPnlToday";
    public static final String SUMMARY_DAY = "day";
    public static final String SUMMARY_VALUE_PREFIX = "value:";

    private RedisKeys() {}

    public static String summary(String userId) {
        return SUMMARY_PREFIX + userId;
    }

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
