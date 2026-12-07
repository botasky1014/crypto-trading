package com.cryptotrading.ledger.service;

import com.cryptotrading.ledger.model.dto.InvariantCheckResult;

/** Checks the ledger invariants 1–3 over the whole tables (design.md 5.4.1, daily job). */
public interface InvariantCheckService {

    /**
     * Counts the violations of each invariant, logs offending rows as errors and updates the metrics
     * {@code ledger_invariant_violations{invariant}} and {@code ledger_invariant_checks_total{result}}.
     */
    InvariantCheckResult check();
}
