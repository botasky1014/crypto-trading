package com.cryptotrading.marketdata.client;

import com.cryptotrading.alpaca.client.AlpacaTradingApi;
import com.cryptotrading.alpaca.model.trading.Asset;
import com.cryptotrading.alpaca.ratelimit.AlpacaRateLimiter;
import com.cryptotrading.alpaca.ratelimit.RateLimitDecision;
import com.cryptotrading.alpaca.ratelimit.RateLimitPriority;
import java.time.Duration;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * Alpaca's asset list, through the starter's client. Takes a {@link RateLimitPriority#BACKGROUND} token
 * first (design.md 5.6); when rejected, waits the suggested time and asks again.
 */
@Component
public class AlpacaAssetClient {

    static final int MAX_TOKEN_REQUESTS = 5;
    static final Duration MIN_WAIT = Duration.ofMillis(100);
    static final Duration MAX_WAIT = Duration.ofSeconds(15);

    private final AlpacaTradingApi tradingApi;
    private final AlpacaRateLimiter rateLimiter;

    public AlpacaAssetClient(AlpacaTradingApi tradingApi, AlpacaRateLimiter rateLimiter) {
        this.tradingApi = tradingApi;
        this.rateLimiter = rateLimiter;
    }

    /**
     * Active crypto assets ({@code GET /v2/assets?asset_class=crypto&status=active}).
     *
     * @throws IllegalStateException when no token was granted after {@value #MAX_TOKEN_REQUESTS} requests
     * @throws com.cryptotrading.alpaca.error.AlpacaException when Alpaca fails (retried by the starter)
     */
    public List<Asset> listActiveCrypto() {
        acquireToken();
        return tradingApi.listCryptoAssets();
    }

    private void acquireToken() {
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
