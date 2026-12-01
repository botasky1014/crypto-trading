package com.cryptotrading.alpaca.config;

import java.net.URI;
import java.nio.file.Path;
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

    private final Resilience resilience = new Resilience();

    private final Streams streams = new Streams();

    private final Recording recording = new Recording();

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

    /**
     * HTTP timeouts. {@code query} and {@code order} are the time until the response headers arrive; the
     * trading API uses a separate HTTP client for each, so the limit depends on the call.
     */
    @Getter
    @Setter
    public static class Timeouts {

        private Duration connect = Duration.ofSeconds(2);

        /** Queries: account, assets, orders, positions, activities, market data. */
        private Duration query = Duration.ofSeconds(3);

        /** Placing and canceling orders. */
        private Duration order = Duration.ofSeconds(5);
    }

    /** The two WebSocket streams (design.md 5.2.3, 5.3.5). */
    @Getter
    @Setter
    public static class Streams {

        /**
         * No frame (message or pong) for this long means the connection is dead: it is dropped and opened
         * again (design.md 5.2.3).
         */
        private Duration idleTimeout = Duration.ofSeconds(30);

        /**
         * Interval of the client's WebSocket pings; their pongs count as traffic, so a quiet stream (no
         * trade updates for minutes) is not taken for dead. Zero turns pings off.
         */
        private Duration pingInterval = Duration.ofSeconds(10);

        /** First reconnect delay; doubles after every failed attempt up to {@link #maxBackoff}. */
        private Duration initialBackoff = Duration.ofSeconds(1);

        private Duration maxBackoff = Duration.ofSeconds(60);

        /** Each delay is randomly up to this share shorter or longer, in percent. */
        private int backoffJitterPercent = 20;
    }

    /**
     * Recording of the raw market data messages for alpaca-mock's replay (format:
     * docs/alpaca-mock/replay-format.md).
     */
    @Getter
    @Setter
    public static class Recording {

        /** Record every received market data message while the stream runs. */
        private boolean enabled;

        /** Directory of the recordings; one file per stream start. */
        private Path directory = Path.of("recordings");
    }

    /**
     * Resilience4j around every Alpaca call (P2-T05). Read once when the clients are built: changes need a
     * restart.
     */
    @Getter
    public static class Resilience {

        private final Retry retry = new Retry();
        private final CircuitBreaker circuitBreaker = new CircuitBreaker();
        private final Bulkhead bulkhead = new Bulkhead();

        /**
         * Exponential backoff with jitter. Retried: queries and cancels on 429, 5xx, I/O errors and
         * timeouts; orders with a {@code client_order_id} only on 429 (design.md 5.3.4, 5.6).
         */
        @Getter
        @Setter
        public static class Retry {

            /** Attempts including the first call. */
            private int maxAttempts = 3;

            private Duration initialInterval = Duration.ofMillis(200);

            private int multiplier = 2;

            /** Jitter: each wait is randomly up to this share shorter or longer, in percent. */
            private int randomizationPercent = 50;
        }

        /** One breaker per API (trading, market data). Only unavailability counts as failure. */
        @Getter
        @Setter
        public static class CircuitBreaker {

            /** Opens when at least this share of the recorded calls failed, in percent. */
            private int failureRatePercent = 50;

            /** No decision before this many calls. */
            private int minimumNumberOfCalls = 20;

            /** The failure rate is computed over the last this many calls. */
            private int slidingWindowSize = 20;

            /** How long an open breaker rejects calls before it lets test calls through (half-open). */
            private Duration waitInOpenState = Duration.ofSeconds(30);

            /** Test calls in the half-open state. */
            private int permittedCallsInHalfOpenState = 5;
        }

        /** Separate concurrency limits, so slow market data calls cannot block trading. */
        @Getter
        @Setter
        public static class Bulkhead {

            private int tradingMaxConcurrentCalls = 20;

            private int marketDataMaxConcurrentCalls = 10;

            /** How long a call waits for a free slot before it fails. */
            private Duration maxWait = Duration.ofMillis(500);
        }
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
