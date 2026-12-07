package com.cryptotrading.ledger.service.impl;

import com.cryptotrading.ledger.config.LedgerProperties;
import com.cryptotrading.ledger.mapper.LedgerInvariantMapper;
import com.cryptotrading.ledger.model.dto.InvariantCheckResult;
import com.cryptotrading.ledger.service.InvariantCheckService;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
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
    private final AtomicLong[] violations = {new AtomicLong(), new AtomicLong(), new AtomicLong()};
    private final Counter ok;
    private final Counter violated;
    private final Counter failed;

    public InvariantCheckServiceImpl(
            LedgerInvariantMapper invariants, LedgerProperties properties, MeterRegistry meters) {
        this.invariants = invariants;
        this.properties = properties;
        for (int i = 0; i < violations.length; i++) {
            Gauge.builder("ledger.invariant.violations", violations[i], AtomicLong::get)
                    .description("Rows violating a ledger invariant at the last check")
                    .tag("invariant", Integer.toString(i + 1))
                    .register(meters);
        }
        this.ok = checks(meters, "ok");
        this.violated = checks(meters, "violated");
        this.failed = checks(meters, "failed");
    }

    private static Counter checks(MeterRegistry meters, String result) {
        return Counter.builder("ledger.invariant.checks")
                .description("Checks of the ledger invariants 1-3 by result")
                .tag("result", result)
                .register(meters);
    }

    @Override
    @Transactional(readOnly = true)
    public InvariantCheckResult check() {
        try {
            InvariantCheckResult result = new InvariantCheckResult(
                    invariants.countUnbalancedPostings(),
                    invariants.countNegativeBalances(),
                    invariants.countBalancesOffEntries());
            violations[0].set(result.unbalancedPostings());
            violations[1].set(result.negativeBalances());
            violations[2].set(result.balancesOffEntries());
            if (result.ok()) {
                ok.increment();
                log.info("Ledger invariants 1-3 hold");
            } else {
                violated.increment();
                int limit = properties.getInvariantCheck().getSampleSize();
                report(1, result.unbalancedPostings(), invariants::unbalancedPostings, limit);
                report(2, result.negativeBalances(), invariants::negativeBalances, limit);
                report(3, result.balancesOffEntries(), invariants::balancesOffEntries, limit);
            }
            return result;
        } catch (RuntimeException e) {
            failed.increment();
            throw e;
        }
    }

    private static void report(int invariant, long count, IntFunction<List<String>> sample, int limit) {
        if (count > 0) {
            log.error("Ledger invariant {} violated by {} row(s), e.g. {}", invariant, count, sample.apply(limit));
        }
    }
}
