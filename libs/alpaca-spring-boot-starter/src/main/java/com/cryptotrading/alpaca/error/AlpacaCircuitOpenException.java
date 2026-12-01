package com.cryptotrading.alpaca.error;

/**
 * The circuit breaker of an Alpaca API is open: the call was not sent. Callers handle it like any other
 * unavailability and try again later (P5: the outbox delays the delivery).
 */
public class AlpacaCircuitOpenException extends AlpacaUnavailableException {

    private static final long serialVersionUID = 1L;

    public AlpacaCircuitOpenException(String message, Throwable cause) {
        super(message, cause);
    }
}
