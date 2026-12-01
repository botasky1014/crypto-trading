package com.cryptotrading.alpaca.client;

import com.cryptotrading.alpaca.model.Symbol;
import com.cryptotrading.alpaca.model.marketdata.BarsPage;
import com.cryptotrading.alpaca.model.marketdata.LatestOrderbooks;
import com.cryptotrading.alpaca.model.marketdata.LatestQuotes;
import java.time.Instant;
import java.util.Collection;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.service.annotation.GetExchange;
import org.springframework.web.service.annotation.HttpExchange;

/**
 * Alpaca crypto market data REST API (v1beta3, location {@code us}). {@code symbols} is a comma-separated
 * list of Alpaca symbols ({@code BTC/USD,ETH/USD}); results are keyed by Alpaca symbol. Errors as in
 * {@link AlpacaTradingApi}.
 */
@HttpExchange("/v1beta3/crypto/us")
public interface AlpacaMarketDataApi {

    /** Largest {@code limit} of a bars request (all symbols together). */
    int MAX_BARS_LIMIT = 10_000;

    /**
     * Historical bars, oldest first. {@code timeframe} is e.g. {@code 1Min}, {@code 1Hour}, {@code 1Day};
     * {@code start} / {@code end} are inclusive.
     */
    @GetExchange("/bars?sort=asc")
    BarsPage getBars(
            @RequestParam("symbols") String symbols,
            @RequestParam("timeframe") String timeframe,
            @RequestParam(name = "start", required = false) @Nullable Instant start,
            @RequestParam(name = "end", required = false) @Nullable Instant end,
            @RequestParam(name = "limit", required = false) @Nullable Integer limit,
            @RequestParam(name = "page_token", required = false) @Nullable String pageToken);

    @GetExchange("/latest/orderbooks")
    LatestOrderbooks getLatestOrderbooks(@RequestParam("symbols") String symbols);

    @GetExchange("/latest/quotes")
    LatestQuotes getLatestQuotes(@RequestParam("symbols") String symbols);

    default LatestOrderbooks getLatestOrderbooks(Collection<Symbol> symbols) {
        return getLatestOrderbooks(join(symbols));
    }

    default LatestQuotes getLatestQuotes(Collection<Symbol> symbols) {
        return getLatestQuotes(join(symbols));
    }

    /** Comma-separated Alpaca symbols. */
    static String join(Collection<Symbol> symbols) {
        return symbols.stream().map(Symbol::value).collect(Collectors.joining(","));
    }
}
