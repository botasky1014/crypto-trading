package com.cryptotrading.alpacamock.config;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import lombok.Getter;
import lombok.Setter;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** Settings of alpaca-mock ({@code mock.*}). Defaults are what the Compose profile {@code mock} runs with. */
@Getter
@Setter
@ConfigurationProperties("mock")
public class MockProperties {

    private static final String NANO = "0.000000001";

    /**
     * Port of the WebSocket streams ({@code /v1beta3/crypto/us}, {@code /stream}), an extra connector next to
     * {@code server.port}. Both ports serve every endpoint; this one is the documented WebSocket port.
     * A negative value turns the extra connector off (tests).
     */
    private int websocketPort = 8098;

    private final Auth auth = new Auth();

    private final Account account = new Account();

    /**
     * The five default pairs as the paper account listed them on 2026-12-06 (P2-T09, {@code alpaca-probe
     * assets}): quantity and price increments of 1e-9; the minimum order size is about 1 USD worth and is
     * changed by Alpaca with the price, so it is a snapshot.
     */
    private List<AssetSettings> assets = new ArrayList<>(List.of(
            new AssetSettings("BTC/USD", "276e2673-764b-4ab6-a611-caf665ca6340", "0.000022899", NANO, NANO),
            new AssetSettings("ETH/USD", "a1733398-6acc-4e92-af24-0d0667f78713", "0.000731853", NANO, NANO),
            new AssetSettings("SOL/USD", "9226ef75-ba41-4a4b-a1b4-96e1a1b818f0", "0.016923337", NANO, NANO),
            new AssetSettings("LTC/USD", "19c466e7-e8f7-43e0-a8c5-f17ec9f5de8d", "0.030835646", NANO, NANO),
            new AssetSettings("DOGE/USD", "03e005f7-4bfc-4616-b1b0-225dd64074fa", "22.940515243", NANO, NANO)));

    private final Fees fees = new Fees();

    private final Replay replay = new Replay();

    private final Streams streams = new Streams();

    /**
     * API key the mock accepts. Not set (default, Compose): every request and stream login is accepted, with
     * or without a key, so that {@code curl localhost:8099/v2/account} works. Set: REST calls need the
     * {@code APCA-API-KEY-ID} / {@code APCA-API-SECRET-KEY} headers and stream logins this key (tests).
     */
    @Getter
    @Setter
    public static class Auth {

        private @Nullable String keyId;

        private @Nullable String secretKey;

        public boolean accepts(@Nullable String key, @Nullable String secret) {
            if (keyId == null || keyId.isBlank()) {
                return true;
            }
            return keyId.equals(key) && secret != null && secret.equals(secretKey);
        }
    }

    /** State of the simulated account after startup and after {@code POST /admin/reset}. */
    @Getter
    @Setter
    public static class Account {

        private String id = "a3c1b0f4-5d8e-4b2a-9c6d-7e8f9a0b1c2d";

        private String accountNumber = "PA3MOCK00001";

        /** Cash in USD (Alpaca paper accounts start with 100,000 USD by default). */
        private BigDecimal initialCash = new BigDecimal("100000");

        private List<PositionSettings> initialPositions = new ArrayList<>(List.of(
                new PositionSettings("BTC/USD", new BigDecimal("0.5"), new BigDecimal("95000")),
                new PositionSettings("ETH/USD", new BigDecimal("5"), new BigDecimal("3500"))));
    }

    /** One position of the initial account. */
    @Getter
    @Setter
    public static class PositionSettings {

        private String symbol = "";

        private BigDecimal qty = BigDecimal.ZERO;

        private BigDecimal avgEntryPrice = BigDecimal.ZERO;

        public PositionSettings() {}

        public PositionSettings(String symbol, BigDecimal qty, BigDecimal avgEntryPrice) {
            this.symbol = symbol;
            this.qty = qty;
            this.avgEntryPrice = avgEntryPrice;
        }
    }

    /** One tradable pair and its trading rules. */
    @Getter
    @Setter
    public static class AssetSettings {

        private String symbol = "";

        private String id = "";

        private BigDecimal minOrderSize = BigDecimal.ZERO;

        private BigDecimal minTradeIncrement = BigDecimal.ZERO;

        private BigDecimal priceIncrement = BigDecimal.ZERO;

        public AssetSettings() {}

        public AssetSettings(
                String symbol, String id, String minOrderSize, String minTradeIncrement, String priceIncrement) {
            this.symbol = symbol;
            this.id = id;
            this.minOrderSize = new BigDecimal(minOrderSize);
            this.minTradeIncrement = new BigDecimal(minTradeIncrement);
            this.priceIncrement = new BigDecimal(priceIncrement);
        }
    }

    /**
     * Crypto fees in basis points of the traded value, charged in the asset received (CFEE activities).
     * Defaults follow Alpaca's published tier 1 (0.15% maker, 0.25% taker); whether the paper account
     * charges them is checked in P2-T09 (Q5).
     */
    @Getter
    @Setter
    public static class Fees {

        private BigDecimal makerBps = new BigDecimal("15");

        private BigDecimal takerBps = new BigDecimal("25");
    }

    /** Market data replay (docs/alpaca-mock/replay-format.md). */
    @Getter
    @Setter
    public static class Replay {

        private boolean enabled = true;

        /** Spring resource location of the recording (gzip JSON Lines). A missing file only logs a warning. */
        private String file = "classpath:replay/replay-default.jsonl.gz";

        /** 1 = original speed, 10 = ten times faster. */
        private double speed = 1.0;

        /** Starts again from the first line at the end of the file. */
        private boolean loop = true;

        /**
         * Moves every {@code t} by whole minutes so that the data looks current (bars stay aligned to the
         * minute); otherwise the recorded timestamps are sent unchanged.
         */
        private boolean shiftTimestamps = true;

        /**
         * With {@link #shiftTimestamps}: each run starts up to a minute late, at the moment when the whole-minute
         * shift makes the replayed timestamps equal to the wall clock, so the end-to-end latency
         * ({@code md_e2e_latency_seconds}) measures the pipeline and not the rounding of the shift (P8-T08).
         * Off: the run starts at once and the data is 0 to 1 minute behind the clock.
         */
        private boolean alignStart = true;
    }

    /** WebSocket behaviour. */
    @Getter
    @Setter
    public static class Streams {

        /**
         * Authenticated market data connections per key; another one gets error 406 "connection limit
         * exceeded" (documented by Alpaca). 0 = unlimited.
         */
        private int marketDataConnectionsPerKey = 1;

        /** Same for trade updates; unlimited until P2-T09 (A2) shows what Alpaca does. */
        private int tradeUpdatesConnectionsPerKey = 0;

        /** Longest time a trade update held back by the reorder fault waits for the next one. */
        private Duration reorderMaxHold = Duration.ofSeconds(1);

        /** A slow client is disconnected when a send blocks longer than this. */
        private Duration sendTimeLimit = Duration.ofSeconds(5);

        private int sendBufferSizeBytes = 1024 * 1024;
    }
}
