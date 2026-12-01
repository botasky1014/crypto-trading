package com.cryptotrading.alpaca.error;

/** Base class of every failure of an Alpaca call. Messages never contain credentials. */
public class AlpacaException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public AlpacaException(String message) {
        super(message);
    }

    public AlpacaException(String message, Throwable cause) {
        super(message, cause);
    }
}
