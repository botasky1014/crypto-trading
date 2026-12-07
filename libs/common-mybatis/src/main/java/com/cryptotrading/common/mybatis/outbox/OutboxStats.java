package com.cryptotrading.common.mybatis.outbox;

import java.time.Duration;
import java.util.Optional;

/**
 * State of the outbox, for metrics.
 *
 * @param pending messages not delivered yet
 * @param stuck pending messages that failed at least the alert threshold of attempts
 * @param oldestPendingAge age of the oldest pending message, empty when nothing is pending
 */
public record OutboxStats(long pending, long stuck, Optional<Duration> oldestPendingAge) {}
