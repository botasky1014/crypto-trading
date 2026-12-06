package com.cryptotrading.marketdata.client;

import com.cryptotrading.alpaca.ratelimit.AlpacaRateLimiter;
import com.cryptotrading.alpaca.ratelimit.RateLimitDecision;
import com.cryptotrading.alpaca.ratelimit.RateLimitPriority;
import java.time.Duration;
import org.springframework.stereotype.Component;

/**
 * Takes a {@link RateLimitPriority#BACKGROUND} token before an Alpaca REST call (design.md 5.6); when rejected,
 * waits the suggested time and asks again. Used by the background jobs' clients.
 */
@Component
class BackgroundTokens {

    static final int MAX_TOKEN_REQUESTS = 5;
    static final Duration MIN_WAIT = Duration.ofMillis(100);
    static final Duration MAX_WAIT = Duration.ofSeconds(15);

    private final AlpacaRateLimiter rateLimiter;

    BackgroundTokens(AlpacaRateLimiter rateLimiter) {
        this.rateLimiter = rateLimiter;
    }

    /** @throws IllegalStateException when no token was granted after {@value #MAX_TOKEN_REQUESTS} requests */
    void acquire() {
        for (int attempt = 1; attempt <= MAX_TOKEN_REQUESTS; attempt++) {
            RateLimitDecision decision = rateLimiter.tryAcquire(RateLimitPriority.BACKGROUND);
            if (decision.allowed()) {
                return;
            }
            sleep(clamp(decision.retryAfter()));
        }
        throw new IllegalStateException(
                "No Alpaca rate limit token after " + MAX_TOKEN_REQUESTS + " requests (priority BACKGROUND)");
    }

    private static Duration clamp(Duration wait) {
        if (wait.compareTo(MIN_WAIT) < 0) {
            return MIN_WAIT;
        }
        return wait.compareTo(MAX_WAIT) > 0 ? MAX_WAIT : wait;
    }

    private static void sleep(Duration wait) {
        try {
            Thread.sleep(wait);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while waiting for an Alpaca rate limit token", e);
        }
    }
}
