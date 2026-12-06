package com.cryptotrading.marketdata.client;

import com.cryptotrading.alpaca.client.AlpacaMarketDataApi;
import com.cryptotrading.alpaca.model.Symbol;
import com.cryptotrading.alpaca.model.marketdata.Orderbook;
import java.util.Collection;
import java.util.Map;
import org.springframework.stereotype.Component;

/** Alpaca's latest order books (REST), after a BACKGROUND rate limit token: one call for all symbols. */
@Component
public class AlpacaOrderbookClient {

    private final AlpacaMarketDataApi marketDataApi;
    private final BackgroundTokens tokens;

    AlpacaOrderbookClient(AlpacaMarketDataApi marketDataApi, BackgroundTokens tokens) {
        this.marketDataApi = marketDataApi;
        this.tokens = tokens;
    }

    /** {@code GET /v1beta3/crypto/us/latest/orderbooks}, by Alpaca symbol. */
    public Map<String, Orderbook> latest(Collection<Symbol> symbols) {
        tokens.acquire();
        return marketDataApi.getLatestOrderbooks(symbols).orderbooks();
    }
}
