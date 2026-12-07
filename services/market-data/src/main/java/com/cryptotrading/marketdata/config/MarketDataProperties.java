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

    private final OrderBook orderbook = new OrderBook();

    private final Bars bars = new Bars();

    private final Push push = new Push();

    /** Browser push (design.md 5.2.5, 7.3). Read at startup. */
    @Getter
    @Setter
    public static class Push {

        /** A WebSocket ticket is valid this long and only once. */
        private Duration ticketTtl = Duration.ofSeconds(30);

        /** At most one ticker / bars message per connection and channel in this interval (coalescing). */
        private Duration tickerInterval = Duration.ofMillis(250);

        /** At most one order book message per connection and channel in this interval. */
        private Duration bookInterval = Duration.ofMillis(500);

        /** Channels one connection may subscribe to. */
        private int maxChannels = 50;

        /**
         * Messages (user notifications, replies) waiting for one connection; a client that falls this far behind is
         * disconnected and loads the state again after reconnecting.
         */
        private int maxQueuedMessages = 256;

        /** How often every instance reads the 24-hour reference prices of the ticker ({@code md:last:*}). */
        private Duration referenceRefresh = Duration.ofSeconds(10);
    }

    /** Bars (P3-T07). Read at startup. */
    @Getter
    @Setter
    public static class Bars {

        /**
         * The new Leader backfills at most this far back (design.md 5.2.2). Also sets how long the 5m / 15m / 1h
         * aggregation accepts late minutes ({@code BarAggregationTopology.graceFor}), so every backfilled minute is
         * aggregated.
         */
        private Duration backfillMax = Duration.ofHours(24);
    }

    /** Local order books (design.md 5.2.4). Intervals are read at startup. */
    @Getter
    @Setter
    public static class OrderBook {

        /** Levels per side written to Redis and published to {@code md.orderbook}. */
        private int depth = 20;

        /** How often changed books are written and published (coalescing). Read at startup. */
        private Duration publishInterval = Duration.ofMillis(200);

        /** How often the Leader compares its books with Alpaca's REST snapshot. Read at startup. */
        private Duration checkInterval = Duration.ofMinutes(5);

        /** Levels per side compared by the check. */
        private int checkDepth = 10;

        /**
         * Share (0 to 1) of the REST snapshot's best price levels missing locally above which a book is rebuilt
         * from the REST snapshot. Books are taken moments apart, so some difference is normal.
         */
        private double checkMaxMismatch = 0.5;
    }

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

        /**
         * How often every instance rewrites Redis {@code md:assets} from the database (P5-T01). Restores the hash
         * after a Redis restart and bounds how long a write racing with a sync can leave old rules there.
         */
        private Duration publishInterval = Duration.ofMinutes(5);

        /** Sync once when the service has started (tests switch it off and call the job themselves). */
        private boolean syncAtStartup = true;

        /** Attempts of the sync at startup before giving up until the next scheduled run. */
        private int startupSyncAttempts = 5;
    }
}
