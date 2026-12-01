package com.cryptotrading.alpaca.config;

/**
 * An Alpaca endpoint is not a paper trading / market data address, or the credentials are missing.
 * Thrown at startup; {@link AlpacaLiveGuardFailureAnalyzer} turns it into a clear report.
 */
public class AlpacaLiveEndpointException extends IllegalStateException {

    private static final long serialVersionUID = 1L;

    public AlpacaLiveEndpointException(String message) {
        super(message);
    }
}
