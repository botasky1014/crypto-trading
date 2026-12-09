package com.cryptotrading.marketdata.controller;

import com.cryptotrading.api.marketdata.BarResponse;
import com.cryptotrading.api.marketdata.MarketDataInternalApi;
import com.cryptotrading.marketdata.service.BarService;
import java.time.Instant;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Internal bar history (design.md 7.2, P7-T05; contract {@link MarketDataInternalApi}): strategy reads the bars it
 * missed after taking over an instance. Scope {@code internal.market-data} (common-web); not in the OpenAPI document.
 */
@RestController
@RequestMapping("/internal/market/{symbol}")
public class InternalMarketController {

    private final BarService bars;

    public InternalMarketController(BarService bars) {
        this.bars = bars;
    }

    @GetMapping("/bars")
    public List<BarResponse> bars(
            @PathVariable String symbol,
            @RequestParam("tf") String timeframe,
            @RequestParam(required = false) @Nullable Instant from,
            @RequestParam(required = false) @Nullable Instant to,
            @RequestParam(required = false) @Nullable Integer limit) {
        return bars.history(symbol, timeframe, from, to, limit);
    }
}
