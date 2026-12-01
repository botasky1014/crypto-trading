package com.cryptotrading.alpaca;

/** Metric and tag names of the Alpaca integration (exported to Prometheus with base units). */
public final class AlpacaMetrics {

    /** Timer of every Alpaca REST call: {@code alpaca_http_requests_seconds} (P2-T03). */
    public static final String HTTP_REQUESTS = "alpaca.http.requests";

    public static final String TAG_ENDPOINT = "endpoint";
    public static final String TAG_STATUS = "status";

    private AlpacaMetrics() {}
}
