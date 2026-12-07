package com.cryptotrading.ledger.model.dto;

/**
 * Result of a check of invariants 1–3: the number of offending postings / balance rows each.
 *
 * @param unbalancedPostings invariant 1: (tx_id, asset) pairs whose entries do not sum to 0
 * @param negativeBalances invariant 2: balance rows with a negative available or frozen
 * @param balancesOffEntries invariant 3: balance rows that differ from the sum of their entries
 */
public record InvariantCheckResult(long unbalancedPostings, long negativeBalances, long balancesOffEntries) {

    public boolean ok() {
        return unbalancedPostings == 0 && negativeBalances == 0 && balancesOffEntries == 0;
    }
}
