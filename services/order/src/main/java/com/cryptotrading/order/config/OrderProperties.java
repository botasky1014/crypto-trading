package com.cryptotrading.order.config;

import java.math.BigDecimal;
import java.time.Duration;
import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** Settings of order ({@code order.*}, Nacos {@code order.yaml}). Mutable: Nacos changes apply without a restart. */
@Getter
@Setter
@ConfigurationProperties(OrderProperties.PREFIX)
public class OrderProperties {

    public static final String PREFIX = "order";

    private final Freeze freeze = new Freeze();

    private final Risk risk = new Risk();

    private final Submit submit = new Submit();

    /** Freeze amounts (design.md 5.4.3). */
    @Getter
    @Setter
    public static class Freeze {

        /** Highest fee rate of a fill (25 bp). */
        private BigDecimal maxFeeRate = new BigDecimal("0.0025");

        /** Price buffer of a market buy by quantity over the best ask (1%). */
        private BigDecimal slippageBuffer = new BigDecimal("0.01");
    }

    /** The call to risk. */
    @Getter
    @Setter
    public static class Risk {

        /** Deadline of RiskService.Check; risk stops working on the call when it passes. */
        private Duration deadline = Duration.ofSeconds(2);
    }

    /** The submit dispatcher (P5-T04): FUNDS_FROZEN orders to Alpaca. */
    @Getter
    @Setter
    public static class Submit {

        /** Whether this instance submits orders (tests of the placement alone turn it off). */
        private boolean enabled = true;

        /** Pause between two polls of {@code submit_outbox} (read at startup). */
        private Duration pollInterval = Duration.ofMillis(200);

        /** Messages claimed per poll. */
        private int batchSize = 20;

        /**
         * How long a claimed message belongs to the claiming instance; longer than the Alpaca call (order timeout
         * 5 s) so a slow call is never taken over. A message of a crashed instance is due again after it.
         */
        private Duration lease = Duration.ofSeconds(60);

        /** Shortest wait when no Alpaca token is available. */
        private Duration minRetryDelay = Duration.ofMillis(100);
    }
}
