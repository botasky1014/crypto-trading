package com.cryptotrading.alpaca.error;

/**
 * Alpaca could not be reached or failed: HTTP 5xx, connection error or timeout. The outcome of a write
 * is unknown; callers look the order up by {@code client_order_id} (design.md 5.3.4).
 */
public class AlpacaUnavailableException extends AlpacaException {

    private static final long serialVersionUID = 1L;

    public AlpacaUnavailableException(String message) {
        super(message);
    }

    public AlpacaUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
