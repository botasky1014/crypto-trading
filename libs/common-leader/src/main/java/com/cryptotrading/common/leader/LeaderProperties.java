package com.cryptotrading.common.leader;

import java.time.Duration;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Leader election settings ({@code crypto-trading.leader.*}). Read once at startup.
 *
 * @param enabled take part in the election (off: never leader)
 * @param role what the leader is responsible for, also the lock name; default {@code spring.application.name}
 * @param lockTtl a lock not renewed for this long is free: the takeover time after a leader crashed
 * @param heartbeat how often the leader renews its lock (well below {@code lockTtl})
 * @param retryInterval how often the other instances try to take the lock
 */
@ConfigurationProperties(LeaderProperties.PREFIX)
public record LeaderProperties(
        @DefaultValue("true") boolean enabled,
        @Nullable String role,
        @DefaultValue("10s") Duration lockTtl,
        @DefaultValue("1s") Duration heartbeat,
        @DefaultValue("500ms") Duration retryInterval) {

    public static final String PREFIX = "crypto-trading.leader";
}
