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
}
