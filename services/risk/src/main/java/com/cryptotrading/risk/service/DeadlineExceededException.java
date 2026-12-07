package com.cryptotrading.risk.service;

/** The caller's deadline passed before the check finished. */
public class DeadlineExceededException extends RuntimeException {

    public DeadlineExceededException(String message) {
        super(message);
    }
}
