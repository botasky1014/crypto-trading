package com.cryptotrading.ledger.config;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.Getter;
import lombok.Setter;
import org.jspecify.annotations.Nullable;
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

    private FeeAdjust feeAdjust = new FeeAdjust();

    /** Estimated trading fee (design.md 5.4.5, P5-T05). Refreshed from Nacos without a restart. */
    @Getter
    @Setter
    public static class Fee {

        static final String DEFAULT_KEY = "default";

        /**
         * Share of the received asset charged per fill (Alpaca's taker fee, 25 bp, docs/verification/alpaca-findings.md);
         * the daily fee reconciliation corrects the difference to Alpaca's real fee. 0 turns fees off.
         */
        private BigDecimal estimatedRate = new BigDecimal("0.0025");

        /**
         * The estimated fee is rounded up to this unit of the charged asset, as Alpaca rounds its fee up to the
         * asset's smallest unit (BTC 0.000000001, observed on the paper account, decided 2026-12-08, P5-T12); key
         * {@value #DEFAULT_KEY} for assets without their own entry. USD is booked in cents by Alpaca.
         */
        private Map<String, BigDecimal> unit =
                new LinkedHashMap<>(Map.of(DEFAULT_KEY, new BigDecimal("0.000000001"), "USD", new BigDecimal("0.01")));

        /** The fee unit of an asset. */
        public BigDecimal unitOf(String asset) {
            BigDecimal own = unit.get(asset);
            return own != null ? own : unit.getOrDefault(DEFAULT_KEY, new BigDecimal("0.000000001"));
        }
    }

    /**
     * Daily fee adjustment (design.md 5.4.5 step 2, P8-T09): per UTC day and asset, the estimated fees are corrected
     * to Alpaca's {@code CFEE} activities; the difference goes to PLATFORM. The schedule
     * ({@code ledger.fee-adjust.cron}) is read at startup, the rest on every run.
     */
    @Getter
    @Setter
    public static class FeeAdjust {

        /**
         * The newest day adjusted is today minus this many days (UTC). Alpaca posts {@code CFEE} at the end of the
         * day; alpaca-mock posts it at the fill, so its profile uses 0 (today, partly).
         */
        private int lagDays = 1;

        /** Days adjusted on every run, newest first; earlier days are adjusted again to pick up late activities. */
        private int lookbackDays = 3;

        /**
         * The oldest UTC day ever adjusted (unset: no limit). Whole days only: Alpaca's {@code CFEE} activities carry
         * a date and no time, so part of a day cannot be compared. Set it to the first whole day after PLATFORM was
         * initialized, or after the Alpaca account lost its activities (alpaca-mock restarted).
         */
        private @Nullable LocalDate startDate;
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
