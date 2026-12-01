package com.cryptotrading.alpaca.error;

import org.jspecify.annotations.Nullable;

/** HTTP 429: the platform key hit Alpaca's rate limit (design.md 5.6). Retry later. */
public class AlpacaRateLimitedException extends AlpacaException {

    private static final long serialVersionUID = 1L;

    public AlpacaRateLimitedException(String request, @Nullable Long alpacaCode, @Nullable String alpacaMessage) {
        super(AlpacaRejectedException.describe("Alpaca rate limit hit by", request, 429, alpacaCode, alpacaMessage));
    }
}
