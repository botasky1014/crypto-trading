package com.cryptotrading.audit.model.dto;

import org.jspecify.annotations.Nullable;

/**
 * Check of one hash chain.
 *
 * @param partition Kafka partition of {@code audit.events}
 * @param ok whether every record links to the previous one, its hash matches its content, and the chain ends at the
 *     head
 * @param recordsChecked records read
 * @param lastSeq last sequence number of the chain head
 * @param brokenSeq first sequence number where the chain is broken; null when ok
 * @param detail what is wrong; null when ok
 */
public record ChainCheckResult(
        int partition,
        boolean ok,
        long recordsChecked,
        long lastSeq,
        @Nullable Long brokenSeq,
        @Nullable String detail) {}
