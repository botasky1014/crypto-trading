package com.cryptotrading.ledger.config;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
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
