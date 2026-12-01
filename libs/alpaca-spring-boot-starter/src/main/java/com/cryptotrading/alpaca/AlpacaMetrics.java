package com.cryptotrading.alpaca;

/** Metric and tag names of the Alpaca integration (exported to Prometheus with base units). */
public final class AlpacaMetrics {

    /** Timer of every Alpaca REST call: {@code alpaca_http_requests_seconds} (P2-T03). */
    public static final String HTTP_REQUESTS = "alpaca.http.requests";

    /** Counter of calls rejected by the token buckets: {@code alpaca_ratelimit_rejected_total} (P2-T04). */
    public static final String RATE_LIMIT_REJECTED = "alpaca.ratelimit.rejected";

    public static final String TAG_ENDPOINT = "endpoint";
    public static final String TAG_STATUS = "status";
    public static final String TAG_BUCKET = "bucket";
    public static final String TAG_PRIORITY = "priority";

    private AlpacaMetrics() {}
}
