package com.cryptotrading.risk.config;

import java.math.BigDecimal;
import java.time.Duration;
import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Rule parameters ({@code risk.*}, Nacos {@code risk.yaml}, design.md 5.5). Mutable: a change in Nacos is rebound
 * into this bean and used by the next check, without a restart.
 */
@Getter
@Setter
@ConfigurationProperties(RiskProperties.PREFIX)
public class RiskProperties {

    public static final String PREFIX = "risk";

    /** R04: largest relative distance of a limit price from the reference price (0.10 = 10%). */
    private BigDecimal maxPriceDeviation = new BigDecimal("0.10");

    /** R05: orders per user in a sliding minute. */
    private int maxOrdersPerMinute = 30;

    /** R03: largest order amount in USD (Alpaca's limit). Not a business setting, so not in risk.yaml. */
    private BigDecimal maxOrderNotional = new BigDecimal("200000");

    /**
     * R02: smallest buy amount in USD for pairs whose rules carry no {@code minOrderNotional} (Alpaca rejects buys
     * below 10 USD, docs/verification/alpaca-findings.md).
     */
    private BigDecimal minBuyNotional = BigDecimal.TEN;

    /** R06: realized loss of the day, as a share of the user's initial funds. Off until P7-T02. */
    private final RatioRule dailyLossLimit = new RatioRule(new BigDecimal("0.5"));

    /** R07: value of one asset (after a buy), as a share of the user's total assets. Off until P7-T02. */
    private final RatioRule concentrationLimit = new RatioRule(new BigDecimal("0.8"));

    private final Assets assets = new Assets();

    /** A rule that is switched on or off and compares a ratio. */
    @Getter
    @Setter
    public static class RatioRule {

        private boolean enabled;

        private BigDecimal ratio;

        RatioRule(BigDecimal ratio) {
            this.ratio = ratio;
        }
    }

    /** Local cache of the asset rules read from Redis {@code md:assets}. */
    @Getter
    @Setter
    public static class Assets {

        /** How long a pair's rules (or their absence) are kept locally; changes also arrive as invalidations. */
        private Duration localCacheTtl = Duration.ofMinutes(5);
    }
}
