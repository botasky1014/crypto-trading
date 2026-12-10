package com.cryptotrading.ledger.service.impl;

import com.cryptotrading.common.observability.metrics.LedgerMetrics;
import com.cryptotrading.ledger.config.LedgerProperties;
import com.cryptotrading.ledger.mapper.LedgerInvariantMapper;
import com.cryptotrading.ledger.model.dto.InvariantCheckResult;
import com.cryptotrading.ledger.service.InvariantCheckService;
import java.util.List;
import java.util.function.IntFunction;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Invariants 1–3 (P4-T08), in one read-only transaction (one snapshot of both tables). Metrics:
 * {@code ledger_invariant_violations{invariant="1|2|3"}} (offending rows at the last check on this instance) and
 * {@code ledger_invariant_checks_total{result="ok|violated|failed"}}.
 */
@Service
public class InvariantCheckServiceImpl implements InvariantCheckService {

    private static final Logger log = LoggerFactory.getLogger(InvariantCheckServiceImpl.class);

    private final LedgerInvariantMapper invariants;
    private final LedgerProperties properties;
    private final LedgerMetrics metrics;

    public InvariantCheckServiceImpl(
            LedgerInvariantMapper invariants, LedgerProperties properties, LedgerMetrics metrics) {
        this.invariants = invariants;
        this.properties = properties;
        this.metrics = metrics;
    }

    @Override
    @Transactional(readOnly = true)
    public InvariantCheckResult check() {
        try {
            InvariantCheckResult result = new InvariantCheckResult(
                    invariants.countUnbalancedPostings(),
                    invariants.countNegativeBalances(),
                    invariants.countBalancesOffEntries());
            metrics.invariantViolations(1, result.unbalancedPostings());
            metrics.invariantViolations(2, result.negativeBalances());
            metrics.invariantViolations(3, result.balancesOffEntries());
            if (result.ok()) {
                metrics.invariantCheck("ok");
                log.info("Ledger invariants 1-3 hold");
            } else {
                metrics.invariantCheck("violated");
                int limit = properties.getInvariantCheck().getSampleSize();
                report(1, result.unbalancedPostings(), invariants::unbalancedPostings, limit);
                report(2, result.negativeBalances(), invariants::negativeBalances, limit);
                report(3, result.balancesOffEntries(), invariants::balancesOffEntries, limit);
            }
            return result;
        } catch (RuntimeException e) {
            metrics.invariantCheck("failed");
            throw e;
        }
    }

    private static void report(int invariant, long count, IntFunction<List<String>> sample, int limit) {
        if (count > 0) {
            log.error("Ledger invariant {} violated by {} row(s), e.g. {}", invariant, count, sample.apply(limit));
        }
    }
}
