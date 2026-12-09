package com.cryptotrading.risk.service;

/**
 * R06 / R07 are switched on but the user's portfolio figures could not be read (no cache and ledger not reachable):
 * the check fails with {@code UNAVAILABLE} instead of passing an unchecked order (P7-T02).
 */
public class PortfolioUnavailableException extends RuntimeException {

    public PortfolioUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
