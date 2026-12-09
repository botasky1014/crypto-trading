package com.cryptotrading.ledger.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.cryptotrading.common.audit.Audited;
import com.cryptotrading.common.core.error.BusinessException;
import com.cryptotrading.common.web.paging.PageResponse;
import com.cryptotrading.ledger.client.AlpacaAccountClient;
import com.cryptotrading.ledger.config.LedgerProperties;
import com.cryptotrading.ledger.exception.LedgerErrorCode;
import com.cryptotrading.ledger.mapper.AccountBalanceMapper;
import com.cryptotrading.ledger.mapper.ReconcileDiffMapper;
import com.cryptotrading.ledger.mapper.ReconcileRunMapper;
import com.cryptotrading.ledger.model.dto.AlpacaHoldings;
import com.cryptotrading.ledger.model.dto.AssetTotals;
import com.cryptotrading.ledger.model.dto.ReconcileDiffView;
import com.cryptotrading.ledger.model.dto.ReconcileRunView;
import com.cryptotrading.ledger.model.entity.ReconcileDiff;
import com.cryptotrading.ledger.model.entity.ReconcileRun;
import com.cryptotrading.ledger.model.enums.ReconcileDiffStatus;
import com.cryptotrading.ledger.model.enums.ReconcileResult;
import com.cryptotrading.ledger.model.enums.ReconcileTrigger;
import com.cryptotrading.ledger.service.LedgerService;
import com.cryptotrading.ledger.service.ReconcileService;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.stream.Collectors;
import net.javacrumbs.shedlock.core.LockConfiguration;
import net.javacrumbs.shedlock.core.LockingTaskExecutor;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Platform reconciliation (P4-T08). Alpaca is read first, outside any transaction; the ledger's totals and the OPEN
 * differences (locked) are then compared and updated in one transaction. One OPEN difference per asset (decided
 * 2026-12-07).
 *
 * <p>Metric {@code ledger_reconcile_runs_total{result}} (ok / diff / failed).
 */
@Service
public class ReconcileServiceImpl implements ReconcileService {

    private static final Logger log = LoggerFactory.getLogger(ReconcileServiceImpl.class);

    static final String LOCK_NAME = "platform-reconcile";
    /** A run that takes longer has hung; the lock is released so another run can start. */
    static final Duration LOCK_AT_MOST_FOR = Duration.ofMinutes(10);

    static final int MAX_ERROR_LENGTH = 2000;

    private final AlpacaAccountClient alpaca;
    private final AccountBalanceMapper balances;
    private final ReconcileDiffMapper diffs;
    private final ReconcileRunMapper runs;
    private final LedgerService ledger;
    private final LedgerProperties properties;
    private final LockingTaskExecutor locks;
    private final TransactionTemplate transaction;
    private final Clock clock;
    private final Map<ReconcileResult, Counter> runCounters = new EnumMap<>(ReconcileResult.class);

    public ReconcileServiceImpl(
            AlpacaAccountClient alpaca,
            AccountBalanceMapper balances,
            ReconcileDiffMapper diffs,
            ReconcileRunMapper runs,
            LedgerService ledger,
            LedgerProperties properties,
            LockingTaskExecutor locks,
            PlatformTransactionManager transactionManager,
            ObjectProvider<Clock> clock,
            MeterRegistry meters) {
        this.alpaca = alpaca;
        this.balances = balances;
        this.diffs = diffs;
        this.runs = runs;
        this.ledger = ledger;
        this.properties = properties;
        this.locks = locks;
        this.transaction = new TransactionTemplate(transactionManager);
        this.clock = clock.getIfAvailable(Clock::systemUTC);
        for (ReconcileResult result : ReconcileResult.values()) {
            runCounters.put(
                    result,
                    Counter.builder("ledger.reconcile.runs")
                            .description("Platform reconciliation runs by result")
                            .tag("result", result.name().toLowerCase(Locale.ROOT))
                            .register(meters));
        }
    }

    @Override
    public ReconcileRunView run(ReconcileTrigger trigger, String actor) {
        LockConfiguration lock = new LockConfiguration(clock.instant(), LOCK_NAME, LOCK_AT_MOST_FOR, Duration.ZERO);
        LockingTaskExecutor.TaskResult<ReconcileRunView> result;
        try {
            result = locks.executeWithLock(() -> runLocked(trigger, actor), lock);
        } catch (RuntimeException e) {
            throw e;
        } catch (Throwable e) {
            throw new IllegalStateException("Reconciliation failed", e);
        }
        ReconcileRunView view = result.getResult();
        if (!result.wasExecuted() || view == null) {
            throw new BusinessException(LedgerErrorCode.RECONCILE_RUNNING, "Another reconciliation is running");
        }
        return view;
    }

    private ReconcileRunView runLocked(ReconcileTrigger trigger, String actor) {
        Instant started = clock.instant();
        try {
            AlpacaHoldings remote = alpaca.holdings();
            ReconcileRunView view =
                    Objects.requireNonNull(transaction.execute(status -> compare(remote, started, trigger, actor)));
            count(view.result());
            if (view.result() == ReconcileResult.DIFF) {
                log.warn(
                        "Reconciliation run {} found {} difference(s): {}",
                        view.id(),
                        view.diffs().size(),
                        view.diffs().stream()
                                .map(d -> d.asset() + " " + d.diff().toPlainString())
                                .collect(Collectors.joining(", ")));
            } else {
                log.info("Reconciliation run {}: every asset within tolerance", view.id());
            }
            return view;
        } catch (RuntimeException e) {
            log.error("Reconciliation failed ({} by {})", trigger, actor, e);
            ReconcileRun run = record(started, trigger, actor, ReconcileResult.FAILED, 0, errorText(e));
            count(ReconcileResult.FAILED);
            return view(run, List.of());
        }
    }

    private void count(ReconcileResult result) {
        Objects.requireNonNull(runCounters.get(result)).increment();
    }

    private ReconcileRunView compare(AlpacaHoldings remote, Instant started, ReconcileTrigger trigger, String actor) {
        Map<String, BigDecimal> local = new TreeMap<>();
        for (AssetTotals row : balances.assetTotals()) {
            local.put(
                    Objects.requireNonNull(row.getAsset()),
                    Objects.requireNonNull(row.getPlatformAvailable())
                            .add(Objects.requireNonNull(row.getPlatformFrozen()))
                            .add(Objects.requireNonNull(row.getAllocated())));
        }
        Map<String, ReconcileDiff> open = diffs.selectOpenForUpdate().stream()
                .collect(Collectors.toMap(d -> Objects.requireNonNull(d.getAsset()), Function.identity()));
        TreeSet<String> assets = new TreeSet<>(local.keySet());
        assets.addAll(remote.balances().keySet());

        Instant now = clock.instant();
        List<ReconcileDiffView> found = new ArrayList<>();
        for (String asset : assets) {
            BigDecimal localTotal = local.getOrDefault(asset, BigDecimal.ZERO);
            BigDecimal remoteTotal = remote.balances().getOrDefault(asset, BigDecimal.ZERO);
            BigDecimal diff = remoteTotal.subtract(localTotal);
            ReconcileDiff existing = open.get(asset);
            if (diff.abs().compareTo(properties.getReconcile().toleranceOf(asset)) > 0) {
                ReconcileDiff row = existing != null ? existing : new ReconcileDiff();
                row.setLocalTotal(localTotal);
                row.setRemoteTotal(remoteTotal);
                row.setDiff(diff);
                row.setLastSeenAt(now);
                if (existing == null) {
                    row.setAsset(asset);
                    row.setDetectedAt(now);
                    row.setStatus(ReconcileDiffStatus.OPEN);
                    diffs.insert(row);
                } else {
                    diffs.updateById(row);
                }
                found.add(view(row));
            } else if (existing != null) {
                existing.setStatus(ReconcileDiffStatus.RESOLVED);
                existing.setResolvedAt(now);
                diffs.updateById(existing);
                log.info("Reconciliation difference {} of {} resolved itself", existing.getId(), asset);
            }
        }
        ReconcileRun run = record(
                started,
                trigger,
                actor,
                found.isEmpty() ? ReconcileResult.OK : ReconcileResult.DIFF,
                found.size(),
                null);
        return view(run, found);
    }

    private ReconcileRun record(
            Instant started,
            ReconcileTrigger trigger,
            String actor,
            ReconcileResult result,
            int count,
            @Nullable String error) {
        ReconcileRun run = new ReconcileRun();
        run.setStartedAt(started);
        run.setFinishedAt(clock.instant());
        run.setTriggerType(trigger);
        run.setTriggeredBy(actor);
        run.setResult(result);
        run.setDiffs(count);
        run.setError(error);
        runs.insert(run);
        return run;
    }

    private static String errorText(RuntimeException e) {
        String text = e.toString();
        return text.length() <= MAX_ERROR_LENGTH ? text : text.substring(0, MAX_ERROR_LENGTH);
    }

    @Override
    public PageResponse<ReconcileDiffView> diffs(@Nullable ReconcileDiffStatus status, int page, int size) {
        Page<ReconcileDiff> result = diffs.selectPage(
                Page.of(page, size),
                new LambdaQueryWrapper<ReconcileDiff>()
                        .eq(status != null, ReconcileDiff::getStatus, status)
                        .orderByDesc(ReconcileDiff::getId));
        return new PageResponse<>(
                result.getRecords().stream().map(ReconcileServiceImpl::view).toList(), page, size, result.getTotal());
    }

    @Override
    @Transactional
    @Audited(
            action = "BALANCE_ADJUST",
            resourceType = LedgerSnapshots.RECONCILE_DIFF,
            resourceId = "#diffId",
            reason = "#reason")
    public ReconcileDiffView confirm(long diffId, String reason, String adminId) {
        ReconcileDiff diff = diffs.selectByIdForUpdate(diffId);
        if (diff == null) {
            throw new BusinessException(
                            LedgerErrorCode.RECONCILE_DIFF_NOT_FOUND, "No reconciliation difference " + diffId)
                    .withProperty("diffId", diffId);
        }
        if (diff.getStatus() != ReconcileDiffStatus.OPEN) {
            throw new BusinessException(
                            LedgerErrorCode.RECONCILE_DIFF_NOT_OPEN,
                            "Reconciliation difference " + diffId + " is " + diff.getStatus())
                    .withProperty("diffId", diffId)
                    .withProperty("status", String.valueOf(diff.getStatus()));
        }
        String asset = Objects.requireNonNull(diff.getAsset());
        BigDecimal amount = Objects.requireNonNull(diff.getDiff());
        ledger.reconcileAdjust(asset, amount, diffId);
        diff.setStatus(ReconcileDiffStatus.CONFIRMED);
        diff.setReason(reason);
        diff.setConfirmedAt(clock.instant());
        diffs.updateById(diff);
        log.info(
                "Admin {} confirmed reconciliation difference {}: {} {} to PLATFORM: {}",
                adminId,
                diffId,
                amount.toPlainString(),
                asset,
                reason);
        return view(diff);
    }

    private static ReconcileRunView view(ReconcileRun run, List<ReconcileDiffView> found) {
        return new ReconcileRunView(
                Objects.requireNonNull(run.getId()),
                Objects.requireNonNull(run.getStartedAt()),
                Objects.requireNonNull(run.getFinishedAt()),
                Objects.requireNonNull(run.getTriggerType()),
                Objects.requireNonNull(run.getResult()),
                found,
                run.getError());
    }

    static ReconcileDiffView view(ReconcileDiff d) {
        ReconcileDiffStatus status = Objects.requireNonNull(d.getStatus());
        return new ReconcileDiffView(
                Objects.requireNonNull(d.getId()),
                Objects.requireNonNull(d.getAsset()),
                Objects.requireNonNull(d.getLocalTotal()),
                Objects.requireNonNull(d.getRemoteTotal()),
                Objects.requireNonNull(d.getDiff()),
                status,
                Objects.requireNonNull(d.getDetectedAt()),
                Objects.requireNonNull(d.getLastSeenAt()),
                d.getReason(),
                d.getConfirmedAt(),
                status == ReconcileDiffStatus.CONFIRMED ? d.getUpdatedBy() : null,
                d.getResolvedAt());
    }
}
