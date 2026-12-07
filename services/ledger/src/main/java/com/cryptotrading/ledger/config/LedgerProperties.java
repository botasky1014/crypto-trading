package com.cryptotrading.ledger.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** Business settings of the ledger ({@code ledger.*}, Nacos {@code ledger.yaml}, design.md 5.10). */
@ConfigurationProperties("ledger")
@Getter
@Setter
public class LedgerProperties {

    private PlatformInit platformInit = new PlatformInit();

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
