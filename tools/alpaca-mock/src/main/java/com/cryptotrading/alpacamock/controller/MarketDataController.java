package com.cryptotrading.alpacamock.controller;

import com.cryptotrading.alpacamock.model.dto.BarsResponse;
import com.cryptotrading.alpacamock.model.dto.LatestOrderbooksResponse;
import com.cryptotrading.alpacamock.model.dto.LatestQuotesResponse;
import com.cryptotrading.alpacamock.service.ExchangeService;
import com.cryptotrading.alpacamock.service.MockApiException;
import java.time.Instant;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Alpaca crypto market data API v1beta3, served from the replayed (or admin-set) market state. */
@RestController
@RequestMapping("/v1beta3/crypto/us")
public class MarketDataController {

    private final ExchangeService exchange;

    public MarketDataController(ExchangeService exchange) {
        this.exchange = exchange;
    }

    @GetMapping("/latest/orderbooks")
    public LatestOrderbooksResponse latestOrderbooks(@RequestParam("symbols") String symbols) {
        return new LatestOrderbooksResponse(exchange.latestOrderbooks(symbols(symbols)));
    }

    @GetMapping("/latest/quotes")
    public LatestQuotesResponse latestQuotes(@RequestParam("symbols") String symbols) {
        return new LatestQuotesResponse(exchange.latestQuotes(symbols(symbols)));
    }

    @GetMapping("/bars")
    public BarsResponse bars(
            @RequestParam("symbols") String symbols,
            @RequestParam("timeframe") String timeframe,
            @RequestParam(name = "start", required = false) @Nullable Instant start,
            @RequestParam(name = "end", required = false) @Nullable Instant end,
            @RequestParam(name = "limit", defaultValue = "1000") int limit,
            @RequestParam(name = "sort", defaultValue = "asc") String sort,
            @RequestParam(name = "page_token", required = false) @Nullable String pageToken) {
        return exchange.bars(
                symbols(symbols), timeframe, start, end, limit, TradingController.ascending(sort), pageToken);
    }

    private static Set<String> symbols(String symbols) {
        Set<String> parsed = TradingController.split(symbols);
        if (parsed == null) {
            throw MockApiException.badRequest("symbols is required");
        }
        return parsed;
    }
}
