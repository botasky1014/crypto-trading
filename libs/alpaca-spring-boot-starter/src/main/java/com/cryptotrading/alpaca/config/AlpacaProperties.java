package com.cryptotrading.alpaca.config;

import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import lombok.Getter;
import lombok.Setter;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Alpaca settings ({@code alpaca.*}). Every default points to the paper trading and market data
 * domains; {@link AlpacaLiveGuard} rejects anything else at startup (design.md 8.3).
 *
 * <p>The credentials are not configured in files: services import the Vault secret with
 * {@code spring.config.import: vault://secret/crypto-trading/alpaca}, and {@link AlpacaVaultCredentials}
 * maps its fields {@code key-id} / {@code secret-key} to {@code alpaca.key-id} / {@code alpaca.secret-key}.
 * Tests set the two properties directly.
 *
 * <p>Mutable (not a record) so that the rate limit values can be refreshed from Nacos. The endpoints
 * are read once, when the clients are created.
 */
@Getter
@Setter
@ConfigurationProperties(AlpacaProperties.PREFIX)
public class AlpacaProperties {

    public static final String PREFIX = "alpaca";

    /** API key ID of the platform account (from Vault). */
    private @Nullable String keyId;

    /** API secret key of the platform account (from Vault). Never logged. */
    private @Nullable String secretKey;

    /** Trading REST API (account, assets, orders, positions, activities). */
    private URI tradingUrl = URI.create("https://paper-api.alpaca.markets");

    /** Market data REST API (bars, order book, quotes). */
    private URI dataUrl = URI.create("https://data.alpaca.markets");

    /** Crypto market data WebSocket. */
    private URI marketDataStreamUrl = URI.create("wss://stream.data.alpaca.markets/v1beta3/crypto/us");

    /** Trade updates WebSocket of the paper account. */
    private URI tradeUpdatesStreamUrl = URI.create("wss://paper-api.alpaca.markets/stream");

    /**
     * Hosts outside alpaca.markets that may be used instead of Alpaca: alpaca-mock (design.md 5.8).
     * Hosts under alpaca.markets are never accepted through this list.
     */
    private List<String> mockHosts = new ArrayList<>(List.of("localhost", "127.0.0.1", "::1", "alpaca-mock"));

    private final Timeouts timeouts = new Timeouts();

    private final RateLimit rateLimit = new RateLimit();

    /** Keeps the credentials out of logs and error messages. */
    @Override
    public String toString() {
        return "AlpacaProperties{keyId=" + mask(keyId) + ", secretKey=" + mask(secretKey) + ", tradingUrl="
                + tradingUrl + ", dataUrl=" + dataUrl + ", marketDataStreamUrl=" + marketDataStreamUrl
                + ", tradeUpdatesStreamUrl=" + tradeUpdatesStreamUrl + ", mockHosts=" + mockHosts + "}";
    }

    private static String mask(@Nullable String value) {
        return value == null || value.isEmpty() ? "<unset>" : "******";
    }

    /** HTTP timeouts (Resilience4j time limits are added in P2-T05). */
    @Getter
    @Setter
    public static class Timeouts {

        private Duration connect = Duration.ofSeconds(2);

        /** Queries: account, assets, orders, positions, market data. */
        private Duration query = Duration.ofSeconds(3);

        /** Placing and canceling orders. */
        private Duration order = Duration.ofSeconds(5);
    }

    /**
     * Two-level token bucket (design.md 5.6). Each bucket holds up to its capacity and refills evenly to
     * full over {@link #refillPeriod}: by default 180 / 20 calls per minute.
     */
    @Getter
    @Setter
    public static class RateLimit {

        /** Global bucket shared by all instances and callers. */
        private int globalCapacity = 180;

        /** Per-user bucket, charged only by user orders (place / cancel). */
        private int userCapacity = 20;

        /** Time in which an empty bucket refills to its capacity. */
        private Duration refillPeriod = Duration.ofMinutes(1);

        /** System queries are rejected when the global bucket has less than this share left. */
        private int systemQueryMinRemainingPercent = 30;

        /** Background work (reconciliation, backfill) is rejected below this share. */
        private int backgroundMinRemainingPercent = 50;

        /** After a 429 the global bucket is emptied and stays closed for this long. */
        private Duration freezeAfterRateLimited = Duration.ofSeconds(10);
    }
}
