package com.cryptotrading.alpaca.ratelimit;

import java.util.Locale;

/** The bucket that rejected a call. */
public enum RateLimitBucket {
    GLOBAL,
    USER;

    String tag() {
        return name().toLowerCase(Locale.ROOT);
    }
}
