package com.cryptotrading.ledger.config;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** Business settings of the ledger ({@code ledger.*}, Nacos {@code ledger.yaml}, design.md 5.10). */
@ConfigurationProperties("ledger")
@Getter
@Setter
public class LedgerProperties {

    private PlatformInit platformInit = new PlatformInit();

    private Provision provision = new Provision();

    private Reconcile reconcile = new Reconcile();

    private InvariantCheck invariantCheck = new InvariantCheck();

    private Fee fee = new Fee();

    /** Estimated trading fee (design.md 5.4.5, P5-T05). Refreshed from Nacos without a restart. */
    @Getter
    @Setter
    public static class Fee {

        /**
         * Share of the received asset charged per fill (Alpaca's taker fee, 25 bp, docs/verification/alpaca-findings.md);
         * the daily fee reconciliation corrects the difference to Alpaca's real fee. 0 turns fees off.
         */
        private BigDecimal estimatedRate = new BigDecimal("0.0025");
    }

    /** Platform reconciliation (design.md 5.4.6, P4-T08). Tolerances are refreshed from Nacos without a restart. */
    @Getter
    @Setter
    public static class Reconcile {

        static final String DEFAULT_KEY = "default";

        /**
         * Largest |remote − local| per asset that is not a difference; key {@value #DEFAULT_KEY} for assets
         * without their own entry (decided 2026-12-07: USD 0.01, others 0.000000001).
         */
        private Map<String, BigDecimal> tolerance =
                new LinkedHashMap<>(Map.of(DEFAULT_KEY, new BigDecimal("0.000000001"), "USD", new BigDecimal("0.01")));

        /** The tolerance of an asset. */
        public BigDecimal toleranceOf(String asset) {
            BigDecimal own = tolerance.get(asset);
            if (own != null) {
                return own;
            }
            return tolerance.getOrDefault(DEFAULT_KEY, BigDecimal.ZERO);
        }
    }

    /** Daily check of invariants 1–3 (design.md 5.4.1, P4-T08). */
    @Getter
    @Setter
    public static class InvariantCheck {

        /** How many offending rows are written to the log per invariant. */
        private int sampleSize = 10;
    }

    /** Opening a user's account (design.md 5.1.1). Refreshed from Nacos without a restart. */
    @Getter
    @Setter
    public static class Provision {

        /** USD allocated from PLATFORM to every new user. */
        private BigDecimal amount = new BigDecimal("1000");

        /** Balance rows created for a new user (design.md 5.4.1), so balances list every asset from the start. */
        private List<String> assets = new ArrayList<>(List.of("USD", "BTC", "ETH", "SOL", "LTC", "DOGE"));
    }

    /** One-time initialization of PLATFORM from the Alpaca account (P4-T02). */
    @Getter
    @Setter
    public static class PlatformInit {

        /** Whether to initialize at startup (off in tests that call the job themselves). */
        private boolean atStartup = true;

        /** Attempts at startup while Alpaca or the database is not reachable (2 s, doubled each time). */
        private int startupAttempts = 6;
    }
}
