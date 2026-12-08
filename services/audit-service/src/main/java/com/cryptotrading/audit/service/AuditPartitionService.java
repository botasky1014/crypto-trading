package com.cryptotrading.audit.service;

import java.time.Instant;

/** Monthly partitions of {@code audit_log} (UTC months). */
public interface AuditPartitionService {

    /** Makes sure the partition containing {@code at} exists (cached per month and instance). */
    void ensure(Instant at);

    /** Makes sure the partitions of {@code now}'s month and of the next month exist (the monthly job). */
    void ensureCurrentAndNext(Instant now);
}
