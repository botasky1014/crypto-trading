package com.cryptotrading.marketdata.client;

import com.cryptotrading.alpaca.client.AlpacaTradingApi;
import com.cryptotrading.alpaca.model.trading.Asset;
import java.util.List;
import org.springframework.stereotype.Component;

/** Alpaca's asset list, through the starter's client, after a BACKGROUND rate limit token. */
@Component
public class AlpacaAssetClient {

    private final AlpacaTradingApi tradingApi;
    private final BackgroundTokens tokens;

    AlpacaAssetClient(AlpacaTradingApi tradingApi, BackgroundTokens tokens) {
        this.tradingApi = tradingApi;
        this.tokens = tokens;
    }

    /**
     * Active crypto assets ({@code GET /v2/assets?asset_class=crypto&status=active}).
     *
     * @throws IllegalStateException when no rate limit token was granted
     * @throws com.cryptotrading.alpaca.error.AlpacaException when Alpaca fails (retried by the starter)
     */
    public List<Asset> listActiveCrypto() {
        tokens.acquire();
        return tradingApi.listCryptoAssets();
    }
}
