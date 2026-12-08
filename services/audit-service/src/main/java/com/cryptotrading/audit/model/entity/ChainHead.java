package com.cryptotrading.audit.model.entity;

/**
 * End of a hash chain ({@code audit_chain_head}) or the start of its check ({@code audit_chain_anchor}).
 *
 * @param partition Kafka partition of {@code audit.events}
 * @param seq last sequence number (0 for an empty chain)
 * @param hash hash of that record (64 zeros for an empty chain)
 */
public record ChainHead(int partition, long seq, String hash) {

    /** prev_hash of the first record of a chain. */
    public static final String GENESIS_HASH = "0".repeat(64);

    public static ChainHead genesis(int partition) {
        return new ChainHead(partition, 0, GENESIS_HASH);
    }
}
