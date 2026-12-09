package com.cryptotrading.account.model.enums;

/** State of an account reset (design.md 5.1.2): it runs until it is done, continuing after failures. */
public enum ResetStatus {
    RUNNING,
    DONE
}
