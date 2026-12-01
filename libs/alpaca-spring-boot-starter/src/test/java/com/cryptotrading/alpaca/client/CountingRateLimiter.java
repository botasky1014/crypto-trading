package com.cryptotrading.alpaca.client;

import com.cryptotrading.alpaca.ratelimit.AlpacaRateLimiter;
import com.cryptotrading.alpaca.ratelimit.RateLimitDecision;
import com.cryptotrading.alpaca.ratelimit.RateLimitPriority;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;

/** Records the 429 notifications of a client; can simulate a failing Redis. */
final class CountingRateLimiter implements AlpacaRateLimiter {

    final AtomicInteger rateLimited = new AtomicInteger();
    private final boolean failing;

    CountingRateLimiter(boolean failing) {
        this.failing = failing;
    }

    @Override
    public RateLimitDecision tryAcquireUserOrder(String userId) {
        return new RateLimitDecision(true, null, Duration.ZERO);
    }

    @Override
    public RateLimitDecision tryAcquire(RateLimitPriority priority) {
        return new RateLimitDecision(true, null, Duration.ZERO);
    }

    @Override
    public void onRateLimited() {
        rateLimited.incrementAndGet();
        if (failing) {
            throw new IllegalStateException("Redis is down");
        }
    }
}
