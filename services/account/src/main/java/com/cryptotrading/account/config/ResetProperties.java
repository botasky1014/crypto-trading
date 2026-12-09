package com.cryptotrading.account.config;

import java.time.Duration;
import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** Self-service reset (design.md 5.1.2, P6-T07); {@code account.reset.*}, Nacos {@code account.yaml}. */
@Getter
@Setter
@ConfigurationProperties(ResetProperties.PREFIX)
public class ResetProperties {

    public static final String PREFIX = "account.reset";

    /** A user may reset once per interval (Redis account:reset-lock:{userId}, set when a reset starts). */
    private Duration interval = Duration.ofHours(24);

    /** How often a waiting step (open orders, fills, settlement) checks again. */
    private Duration pollInterval = Duration.ofSeconds(2);

    /** An instance runs a reset at most this long; whatever is left is continued by the recovery job. */
    private Duration maxRunTime = Duration.ofMinutes(10);

    /** A running reset without a heartbeat for this long is stuck and continued by the recovery job. */
    private Duration stuckAfter = Duration.ofMinutes(5);

    /** Rounds of market sells; what is still left afterwards goes to PLATFORM (decided 2026-12-09). */
    private int sellRounds = 3;

    /** The recovery job runs with this delay. */
    private Duration recoveryInterval = Duration.ofMinutes(1);
}
