package com.cryptotrading.api.marketdata;

import java.time.Instant;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.service.annotation.GetExchange;
import org.springframework.web.service.annotation.HttpExchange;

/**
 * market-data's internal API (design.md 7.2, P7-T05): only service clients with scope {@code internal.market-data};
 * never through the gateway. Create a client with
 * {@code internalHttpClients.create(MarketDataInternalApi.class, MarketDataInternalApi.SERVICE)}. Errors are Problem
 * Details with market-data's codes (e.g. 404 SYMBOL_NOT_FOUND, 400 INVALID_TIMEFRAME), thrown as RestClient
 * exceptions.
 */
@HttpExchange("/internal")
public interface MarketDataInternalApi {

    /** {@code spring.application.name} of market-data: the service id for discovery. */
    String SERVICE = "market-data";

    /** Largest {@code limit} of {@link #bars}. */
    int MAX_BARS = 1500;

    /**
     * Bars of a pair, oldest first: the latest {@code limit} bars that start in [from, to). Same rows as the public
     * {@code GET /api/market/{symbol}/bars}; the newest bar may still be open (its values change until it ends).
     *
     * @param symbol pair in path format, e.g. {@code BTC-USD}
     * @param timeframe 1m, 5m, 15m, 1h or 1d
     * @param from start of the range (inclusive); default {@code to - limit bars}
     * @param to end of the range (exclusive); default now
     * @param limit 1 to {@value #MAX_BARS}; default 500
     */
    @GetExchange("/market/{symbol}/bars")
    List<BarResponse> bars(
            @PathVariable String symbol,
            @RequestParam("tf") String timeframe,
            @RequestParam(required = false) @Nullable Instant from,
            @RequestParam(required = false) @Nullable Instant to,
            @RequestParam(required = false) @Nullable Integer limit);
}
