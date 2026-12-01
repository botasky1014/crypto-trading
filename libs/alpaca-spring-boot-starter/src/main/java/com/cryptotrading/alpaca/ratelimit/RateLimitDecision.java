package com.cryptotrading.alpaca.ratelimit;

import java.time.Duration;
import org.jspecify.annotations.Nullable;

/**
 * Result of a token request. When rejected, nothing was charged; {@code retryAfter} estimates when the
 * rejecting bucket will have enough tokens (other callers may take them first). A user order is then
 * delivered later by the outbox, not dropped (design.md 5.6).
 */
public record RateLimitDecision(boolean allowed, @Nullable RateLimitBucket rejectedBy, Duration retryAfter) {

    static final RateLimitDecision ALLOWED = new RateLimitDecision(true, null, Duration.ZERO);

    static RateLimitDecision rejected(RateLimitBucket bucket, Duration retryAfter) {
        return new RateLimitDecision(false, bucket, retryAfter);
    }
}
