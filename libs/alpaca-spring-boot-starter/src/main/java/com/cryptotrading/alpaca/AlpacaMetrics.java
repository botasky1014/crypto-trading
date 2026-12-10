package com.cryptotrading.alpaca;

import java.util.List;

/** Metric and tag names of the Alpaca integration (exported to Prometheus with base units). */
public final class AlpacaMetrics {

    /** Timer of every Alpaca REST call: {@code alpaca_http_requests_seconds} (P2-T03). */
    public static final String HTTP_REQUESTS = "alpaca.http.requests";

    /** Counter of calls rejected by the token buckets: {@code alpaca_ratelimit_rejected_total} (P2-T04). */
    public static final String RATE_LIMIT_REJECTED = "alpaca.ratelimit.rejected";

    /** Reconnects of the WebSocket streams: {@code md_ws_reconnect_total{stream,reason}} (P2-T06). */
    public static final String WS_RECONNECT = "md.ws.reconnect";

    /** Messages received by the WebSocket streams: {@code md_ws_messages_total{stream,type}} (P2-T06). */
    public static final String WS_MESSAGES = "md.ws.messages";

    /** Reasons of {@link #WS_RECONNECT}; each series exists at 0 from the start of a stream (P8-T04). */
    public static final List<String> RECONNECT_REASONS = List.of("connect_failed", "closed", "error", "idle");

    public static final String TAG_ENDPOINT = "endpoint";
    public static final String TAG_STATUS = "status";
    public static final String TAG_BUCKET = "bucket";
    public static final String TAG_PRIORITY = "priority";

    private AlpacaMetrics() {}
}
