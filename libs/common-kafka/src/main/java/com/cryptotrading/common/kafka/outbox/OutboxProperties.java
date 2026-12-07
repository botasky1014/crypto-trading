package com.cryptotrading.common.kafka.outbox;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Settings of the outbox dispatcher ({@code crypto-trading.outbox.*}). Read once at startup.
 *
 * @param enabled whether this instance delivers messages; the dispatcher also needs the {@code outbox} table
 * @param pollInterval pause between two polls when the previous one found less than a full batch
 * @param batchSize messages locked and sent per transaction
 * @param sendTimeout how long one Kafka send may take before it counts as failed
 * @param initialBackoff delay before the first retry of a failed message; doubled on every further failure
 * @param maxBackoff longest delay between two attempts; delivery is retried forever
 * @param alertAttempts failed attempts after which a message counts as stuck (error log, metric {@code
 *     outbox_stuck_current})
 * @param retention how long delivered messages are kept
 * @param cleanupInterval how often delivered messages older than {@code retention} are deleted
 * @param statsInterval how often the gauges are read from the table
 */
@ConfigurationProperties(OutboxProperties.PREFIX)
public record OutboxProperties(
        @DefaultValue("true") boolean enabled,
        @DefaultValue("200ms") Duration pollInterval,
        @DefaultValue("100") int batchSize,
        @DefaultValue("10s") Duration sendTimeout,
        @DefaultValue("1s") Duration initialBackoff,
        @DefaultValue("5m") Duration maxBackoff,
        @DefaultValue("10") int alertAttempts,
        @DefaultValue("3d") Duration retention,
        @DefaultValue("1h") Duration cleanupInterval,
        @DefaultValue("15s") Duration statsInterval) {

    public static final String PREFIX = "crypto-trading.outbox";

    /** Delay before the next attempt of a message that has now failed {@code attempts} times. */
    public Duration backoff(int attempts) {
        int doublings = Math.min(Math.max(attempts - 1, 0), 30);
        Duration delay = initialBackoff.multipliedBy(1L << doublings);
        return delay.compareTo(maxBackoff) > 0 ? maxBackoff : delay;
    }
}
