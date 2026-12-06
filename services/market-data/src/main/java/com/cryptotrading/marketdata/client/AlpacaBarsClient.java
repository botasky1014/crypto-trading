package com.cryptotrading.marketdata.client;

import com.cryptotrading.alpaca.client.AlpacaMarketDataApi;
import com.cryptotrading.alpaca.model.Symbol;
import com.cryptotrading.alpaca.model.marketdata.Bar;
import com.cryptotrading.alpaca.model.marketdata.BarsPage;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Component;

/** Alpaca's historical minute bars (REST), page by page, a BACKGROUND rate limit token per page. */
@Component
public class AlpacaBarsClient {

    static final String ONE_MINUTE = "1Min";

    private final AlpacaMarketDataApi marketDataApi;
    private final BackgroundTokens tokens;

    AlpacaBarsClient(AlpacaMarketDataApi marketDataApi, BackgroundTokens tokens) {
        this.marketDataApi = marketDataApi;
        this.tokens = tokens;
    }

    /** Minute bars of {@code symbol} that start in {@code [start, end]}, oldest first. */
    public List<Bar> minuteBars(Symbol symbol, Instant start, Instant end) {
        List<Bar> bars = new ArrayList<>();
        String pageToken = null;
        do {
            tokens.acquire();
            BarsPage page = marketDataApi.getBars(
                    symbol.value(), ONE_MINUTE, start, end, AlpacaMarketDataApi.MAX_BARS_LIMIT, pageToken);
            bars.addAll(page.bars().getOrDefault(symbol.value(), List.of()));
            pageToken = page.nextPageToken();
        } while (pageToken != null);
        return bars;
    }
}
