package com.cryptotrading.account.model.enums;

/** Lifecycle state of a user profile. */
public enum UserStatus {
    ACTIVE,
    /** A self-service reset is running (design.md 5.1.2); set from P6 on. */
    RESETTING
}
