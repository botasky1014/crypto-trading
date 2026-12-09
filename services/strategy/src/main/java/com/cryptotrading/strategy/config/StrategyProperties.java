package com.cryptotrading.strategy.config;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** strategy business settings (design.md 5.10); {@code strategy.*}, Nacos {@code strategy.yaml}, applied on change. */
@Getter
@Setter
@ConfigurationProperties(StrategyProperties.PREFIX)
public class StrategyProperties {

    public static final String PREFIX = "strategy";

    /** At most this many RUNNING instances per user (design.md 5.7.2). */
    private int maxRunningPerUser = 5;

    private Dca dca = new Dca();

    private RuntimeSettings runtime = new RuntimeSettings();

    private Grid grid = new Grid();

    @Getter
    @Setter
    public static class Dca {

        /** Intervals a DCA instance may use: a subset of the schema's 1h, 1d, 1w. */
        private List<String> intervals = new ArrayList<>(List.of("1h", "1d", "1w"));
    }

    /** Grid instances (design.md 5.7.2, P7-T08); defaults in code, not in Nacos. */
    @Getter
    @Setter
    public static class Grid {

        /** A rejected, expired or canceled order of a level is placed again after this (as a new signal). */
        private Duration retryAfter = Duration.ofMinutes(5);

        /**
         * At most this many orders per {@link #batchInterval} per instance: a grid's first orders go in batches, so
         * they stay within the user's token bucket and risk R05.
         */
        private int batchSize = 10;

        /** The batch window; also how often a grid reads the last price and its orders' statuses. */
        private Duration batchInterval = Duration.ofMinutes(1);

        /** How often the open orders of paused and deleted instances are canceled (job/InactiveOrdersCancelJob). */
        private Duration cancelInterval = Duration.ofSeconds(15);
    }

    /** Execution of running instances (design.md 5.7.2, P7-T05); defaults in code, not in Nacos. */
    @Getter
    @Setter
    public static class RuntimeSettings {

        /** Off: this service instance registers no lease and runs no instance (tests of the API only). */
        private boolean enabled = true;

        /** Lease of this service instance (Redis strategy:instances:{id}); renewed at every rebalance. */
        private Duration leaseTtl = Duration.ofSeconds(15);

        /**
         * How often the live service instances are read and the owned set recomputed (also the lease renewal).
         * Read once at startup by the scheduler ({@code strategy.runtime.rebalance-interval}).
         */
        private Duration rebalanceInterval = Duration.ofSeconds(5);

        /** Lifetime of a snapshot (strategy:state:{id}), extended by every write. */
        private Duration snapshotTtl = Duration.ofDays(7);

        /** A runner without events writes its snapshot at least this often (keeps it alive, checks ownership). */
        private Duration heartbeat = Duration.ofHours(1);

        /** Delay after a daily bar ends before it is read from market-data (it is not on Kafka). */
        private Duration historyPollDelay = Duration.ofMinutes(1);

        /** Attempts to read the bar history before an instance goes on with live bars only. */
        private int historyAttempts = 3;

        /** Events waiting for one instance; more are dropped with a warning. */
        private int queueCapacity = 10_000;
    }
}
