package com.cryptotrading.marketdata.service.impl;

import com.cryptotrading.alpaca.model.Symbol;
import com.cryptotrading.common.core.error.BusinessException;
import com.cryptotrading.marketdata.exception.MarketDataErrorCode;
import com.cryptotrading.marketdata.service.AssetService;
import org.springframework.stereotype.Component;

/** Resolves the pair of a URL path ({@code BTC-USD}) to a known asset. */
@Component
class Symbols {

    private final AssetService assets;

    Symbols(AssetService assets) {
        this.assets = assets;
    }

    /** Returns the pair in Alpaca format, e.g. {@code BTC/USD}; fails for an invalid or unknown pair. */
    String known(String pathSymbol) {
        Symbol symbol;
        try {
            symbol = Symbol.fromPath(pathSymbol);
        } catch (IllegalArgumentException e) {
            throw new BusinessException(MarketDataErrorCode.INVALID_SYMBOL, "Not a trading pair: " + pathSymbol);
        }
        if (assets.find(symbol.value()).isEmpty()) {
            throw new BusinessException(
                    MarketDataErrorCode.SYMBOL_NOT_FOUND, "Unknown trading pair: " + symbol.value());
        }
        return symbol.value();
    }
}
