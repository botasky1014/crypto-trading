package com.cryptotrading.ledger.service.impl;

import com.cryptotrading.ledger.client.AlpacaAccountClient;
import com.cryptotrading.ledger.config.LedgerProperties;
import com.cryptotrading.ledger.mapper.LedgerEntryMapper;
import com.cryptotrading.ledger.model.FeeAdjustments;
import com.cryptotrading.ledger.model.FeeAdjustments.Adjustment;
import com.cryptotrading.ledger.model.FeeAdjustments.DayAsset;
import com.cryptotrading.ledger.model.dto.DayAssetFee;
import com.cryptotrading.ledger.model.dto.FeeAdjustResult;
import com.cryptotrading.ledger.service.FeeAdjustService;
import com.cryptotrading.ledger.service.LedgerService;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import net.javacrumbs.shedlock.core.LockConfiguration;
import net.javacrumbs.shedlock.core.LockingTaskExecutor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

/**
 * Daily fee adjustment (P8-T09). Alpaca is read first, outside any transaction; the ledger's fees are then read and
 * every difference is posted through {@link LedgerService#adjustFee} (its own transaction, audited as
 * {@code FEE_ADJUST}) with {@code ref_type} {@value #REF_TYPE} and the day as {@code ref_id}. The lock keeps two runs
 * from posting the same difference.
 */
@Service
public class FeeAdjustServiceImpl implements FeeAdjustService {

    private static final Logger log = LoggerFactory.getLogger(FeeAdjustServiceImpl.class);

    static final String LOCK_NAME = "fee-adjust";
    /** A run that takes longer has hung; the lock is released so another run can start. */
    static final Duration LOCK_AT_MOST_FOR = Duration.ofMinutes(10);

    /** {@code ref_type} of the adjustments; {@code ref_id} is the corrected UTC day (ISO date). */
    public static final String REF_TYPE = "FEE_DAY";

    private final AlpacaAccountClient alpaca;
    private final LedgerEntryMapper entries;
    private final LedgerService ledger;
    private final LedgerProperties properties;
    private final LockingTaskExecutor locks;
    private final Clock clock;

    public FeeAdjustServiceImpl(
            AlpacaAccountClient alpaca,
            LedgerEntryMapper entries,
            LedgerService ledger,
            LedgerProperties properties,
            LockingTaskExecutor locks,
            ObjectProvider<Clock> clock) {
        this.alpaca = alpaca;
        this.entries = entries;
        this.ledger = ledger;
        this.properties = properties;
        this.locks = locks;
        this.clock = clock.getIfAvailable(Clock::systemUTC);
    }

    @Override
    public FeeAdjustResult run() {
        LedgerProperties.FeeAdjust settings = properties.getFeeAdjust();
        LocalDate today = LocalDate.ofInstant(clock.instant(), ZoneOffset.UTC);
        LocalDate last = today.minusDays(Math.max(0, settings.getLagDays()));
        LocalDate first = last.minusDays(Math.max(1, settings.getLookbackDays()) - 1L);
        LocalDate startDate = settings.getStartDate();
        if (startDate != null && startDate.isAfter(first)) {
            first = startDate;
        }
        if (first.isAfter(last)) {
            return FeeAdjustResult.none(first, last);
        }
        LocalDate firstDay = first;
        LockConfiguration lock = new LockConfiguration(clock.instant(), LOCK_NAME, LOCK_AT_MOST_FOR, Duration.ZERO);
        LockingTaskExecutor.TaskResult<FeeAdjustResult> result;
        try {
            result = locks.executeWithLock(() -> runLocked(firstDay, last), lock);
        } catch (RuntimeException e) {
            throw e;
        } catch (Throwable e) {
            throw new IllegalStateException("Fee adjustment failed", e);
        }
        FeeAdjustResult view = result.getResult();
        if (!result.wasExecuted() || view == null) {
            log.info("Fee adjustment skipped: another instance is running it");
            return FeeAdjustResult.none(first, last);
        }
        return view;
    }

    private FeeAdjustResult runLocked(LocalDate first, LocalDate last) {
        Map<DayAsset, BigDecimal> alpacaFees = alpaca.cryptoFees(first, last);
        Map<DayAsset, BigDecimal> ledgerFees = new TreeMap<>();
        LocalDate end = last.plusDays(1);
        for (DayAssetFee row : entries.platformFees(
                first.atStartOfDay().toInstant(ZoneOffset.UTC),
                end.atStartOfDay().toInstant(ZoneOffset.UTC),
                first.toString(),
                end.toString())) {
            ledgerFees.put(
                    new DayAsset(Objects.requireNonNull(row.getDay()), Objects.requireNonNull(row.getAsset())),
                    Objects.requireNonNull(row.getFee()));
        }
        FeeAdjustments.Plan plan = FeeAdjustments.plan(ledgerFees, alpacaFees);
        for (Adjustment adjustment : plan.adjustments()) {
            DayAsset key = adjustment.key();
            ledger.adjustFee(
                    null, key.asset(), adjustment.refund(), REF_TYPE, key.day().toString());
            log.info(
                    "Fee adjustment {} {}: ledger {}, Alpaca {}, refund to PLATFORM {}",
                    key.day(),
                    key.asset(),
                    adjustment.ledgerFee().toPlainString(),
                    adjustment.alpacaFee().toPlainString(),
                    adjustment.refund().toPlainString());
        }
        if (!plan.waiting().isEmpty()) {
            log.warn("Fee adjustment: no Alpaca CFEE yet for {}, not adjusted", plan.waiting());
        }
        log.info(
                "Fee adjustment {} to {}: {} posting(s), {} waiting",
                first,
                last,
                plan.adjustments().size(),
                plan.waiting().size());
        return new FeeAdjustResult(first, last, plan.adjustments(), plan.waiting());
    }
}
