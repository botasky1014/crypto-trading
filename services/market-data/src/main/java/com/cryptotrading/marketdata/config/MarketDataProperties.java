package com.cryptotrading.marketdata.config;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Settings of market-data ({@code market-data.*}, Nacos {@code market-data.yaml}). Mutable so that Nacos
 * changes are applied without a restart; {@code assets.sync-cron} is read once at startup.
 */
@Getter
@Setter
@ConfigurationProperties(MarketDataProperties.PREFIX)
public class MarketDataProperties {

    public static final String PREFIX = "market-data";

    /** Default trading pairs in Alpaca format (design.md 2.1), in display order. */
    private List<String> subscriptions = new ArrayList<>();

    private final Assets assets = new Assets();

    @Getter
    @Setter
    public static class Assets {

        /** Smallest buy order amount in USD; Alpaca does not publish it (P2-T09: 10 USD). */
        private BigDecimal minOrderNotional = BigDecimal.TEN;

        /** Daily sync from Alpaca (Spring cron, UTC). Read at startup. */
        private String syncCron = "0 5 0 * * *";

        /**
         * Lifetime of an entry in the local cache. Changes are broadcast at once; this only bounds how
         * long an instance that missed the broadcast (e.g. Redis reconnecting) serves old rules.
         */
        private Duration localCacheTtl = Duration.ofMinutes(10);

        /**
         * Lifetime of an entry in Redis ({@code md:asset:{symbol}}). Bounds how long a value written by a
         * reader that raced with an invalidation can stay there.
         */
        private Duration redisCacheTtl = Duration.ofHours(1);

        /** How long other instances skip the sync after one ran (ShedLock lockAtLeastFor). */
        private Duration syncMinInterval = Duration.ofMinutes(1);

        /** Sync once when the service has started (tests switch it off and call the job themselves). */
        private boolean syncAtStartup = true;

        /** Attempts of the sync at startup before giving up until the next scheduled run. */
        private int startupSyncAttempts = 5;
    }
}
