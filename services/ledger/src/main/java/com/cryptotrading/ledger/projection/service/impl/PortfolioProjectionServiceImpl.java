package com.cryptotrading.ledger.projection.service.impl;

import com.cryptotrading.common.core.money.Decimals;
import com.cryptotrading.ledger.projection.client.PortfolioSummaryCache;
import com.cryptotrading.ledger.projection.mapper.PendingLegMapper;
import com.cryptotrading.ledger.projection.mapper.PnlDailyMapper;
import com.cryptotrading.ledger.projection.mapper.PortfolioAccountMapper;
import com.cryptotrading.ledger.projection.mapper.PositionMapper;
import com.cryptotrading.ledger.projection.mapper.ProjectionReplayMapper;
import com.cryptotrading.ledger.projection.model.CostRules;
import com.cryptotrading.ledger.projection.model.Holding;
import com.cryptotrading.ledger.projection.model.ProjectionEvent;
import com.cryptotrading.ledger.projection.model.dto.RebuildResult;
import com.cryptotrading.ledger.projection.model.entity.PendingLeg;
import com.cryptotrading.ledger.projection.model.entity.Position;
import com.cryptotrading.ledger.projection.model.entity.ReplayRow;
import com.cryptotrading.ledger.projection.service.PortfolioProjectionService;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.HashSet;
import java.util.Objects;
import java.util.Set;
import org.apache.ibatis.cursor.Cursor;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Service
public class PortfolioProjectionServiceImpl implements PortfolioProjectionService {

    private static final Logger log = LoggerFactory.getLogger(PortfolioProjectionServiceImpl.class);

    private final PositionMapper positions;
    private final PendingLegMapper pendingLegs;
    private final PnlDailyMapper pnl;
    private final PortfolioAccountMapper accounts;
    private final ProjectionReplayMapper replay;
    private final PortfolioSummaryCache summaries;
    private final Clock clock;

    public PortfolioProjectionServiceImpl(
            PositionMapper positions,
            PendingLegMapper pendingLegs,
            PnlDailyMapper pnl,
            PortfolioAccountMapper accounts,
            ProjectionReplayMapper replay,
            PortfolioSummaryCache summaries,
            ObjectProvider<Clock> clock) {
        this.positions = positions;
        this.pendingLegs = pendingLegs;
        this.pnl = pnl;
        this.accounts = accounts;
        this.replay = replay;
        this.summaries = summaries;
        this.clock = clock.getIfAvailable(Clock::systemUTC);
    }

    @Override
    @Transactional
    public void apply(ProjectionEvent event) {
        if (applyOne(event)) {
            String userId = event.userId();
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    summaries.evict(userId);
                }
            });
        }
    }

    @Override
    @Transactional
    public RebuildResult rebuild() {
        long started = System.nanoTime();
        // TRUNCATE holds an exclusive lock until commit: the listener waits on its first SELECT ... FOR UPDATE.
        positions.truncate();
        long events = 0;
        Set<String> users = new HashSet<>();
        Set<String> balances = new HashSet<>();
        try (Cursor<ReplayRow> rows = replay.replay()) {
            for (ReplayRow row : rows) {
                ProjectionEvent event = toEvent(row);
                applyOne(event);
                events++;
                users.add(event.userId());
                balances.add(event.userId() + ':' + event.asset());
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                users.forEach(summaries::evict);
            }
        });
        long millis = (System.nanoTime() - started) / 1_000_000;
        log.info("Portfolio read model rebuilt: {} events, {} positions, {} ms", events, balances.size(), millis);
        return new RebuildResult(events, balances.size(), millis);
    }

    @Override
    @Transactional
    public int dropPendingLegs(Instant before) {
        int dropped = pendingLegs.deleteOlderThan(before);
        if (dropped > 0) {
            log.warn("Dropped {} TRADE legs whose other leg never arrived", dropped);
        }
        return dropped;
    }

    /** True when the event changed the read model. */
    private boolean applyOne(ProjectionEvent event) {
        if (ProjectionEvent.PLATFORM_USER_ID.equals(event.userId())) {
            return false;
        }
        Position current = positions.selectForUpdate(event.userId(), event.asset());
        if (isApplied(current, event.balanceVersion())) {
            return false;
        }
        if (!ProjectionEvent.TRADE.equals(event.entryType())) {
            Holding.Change change = CostRules.single(holding(current), event);
            save(event, change.holding());
            addRealized(event.userId(), event.occurredAt(), change.realized());
            updateInitialFunds(event);
            return true;
        }
        PendingLeg waiting = pendingLegs.selectOther(event.txId(), event.userId(), event.asset());
        if (waiting == null) {
            pendingLegs.insert(pending(event));
            return false;
        }
        pendingLegs.delete(event.txId(), event.userId(), Objects.requireNonNull(waiting.getAsset()));
        ProjectionEvent first = fromPending(waiting, event);
        Position firstPosition = positions.selectForUpdate(first.userId(), first.asset());
        if (isApplied(firstPosition, first.balanceVersion())) {
            // A leftover leg its balance already moved past: this leg goes alone.
            Holding.Change change = CostRules.single(holding(current), event);
            save(event, change.holding());
            return true;
        }
        CostRules.TradeChanges changes = CostRules.trade(holding(firstPosition), first, holding(current), event);
        save(first, changes.first().holding());
        save(event, changes.second().holding());
        addRealized(event.userId(), event.occurredAt(), changes.realized());
        return true;
    }

    /** ALLOCATE / RECLAIM of USD; serialized by the lock on the user's USD position. */
    private void updateInitialFunds(ProjectionEvent event) {
        if (!event.isUsd()) {
            return;
        }
        BigDecimal stored = accounts.selectInitialFunds(event.userId());
        BigDecimal current = stored == null ? BigDecimal.ZERO : stored;
        BigDecimal next = CostRules.initialFunds(current, event);
        if (stored == null || !Decimals.eq(current, next)) {
            accounts.upsert(event.userId(), next, clock.instant());
        }
    }

    private static boolean isApplied(@Nullable Position position, long version) {
        return position != null && position.getBalanceVersion() >= version;
    }

    private static Holding holding(@Nullable Position position) {
        if (position == null) {
            return Holding.EMPTY;
        }
        return new Holding(Objects.requireNonNull(position.getQty()), Objects.requireNonNull(position.getCost()));
    }

    private void save(ProjectionEvent event, Holding computed) {
        Holding holding = CostRules.align(computed, event.qtyAfter(), event.isUsd());
        if (!event.isUsd() && !Decimals.eq(holding.qty(), computed.qty())) {
            log.warn(
                    "Position {}:{} was {} by the read model but {} by the ledger (version {}); using the ledger's",
                    event.userId(),
                    event.asset(),
                    computed.qty(),
                    event.qtyAfter(),
                    event.balanceVersion());
        }
        Position row = new Position();
        row.setUserId(event.userId());
        row.setAsset(event.asset());
        row.setQty(holding.qty());
        row.setCost(holding.cost());
        row.setAvgCost(holding.avgCost());
        row.setBalanceVersion(event.balanceVersion());
        row.setUpdatedAt(clock.instant());
        positions.upsert(row);
    }

    private void addRealized(String userId, Instant at, BigDecimal realized) {
        if (realized.signum() != 0) {
            pnl.add(userId, LocalDate.ofInstant(at, ZoneOffset.UTC), realized, clock.instant());
        }
    }

    private static PendingLeg pending(ProjectionEvent event) {
        PendingLeg leg = new PendingLeg();
        leg.setTxId(event.txId());
        leg.setUserId(event.userId());
        leg.setAsset(event.asset());
        leg.setQtyDelta(event.qtyDelta());
        leg.setQtyAfter(event.qtyAfter());
        leg.setBalanceVersion(event.balanceVersion());
        leg.setOccurredAt(event.occurredAt());
        return leg;
    }

    private static ProjectionEvent fromPending(PendingLeg leg, ProjectionEvent other) {
        return new ProjectionEvent(
                other.userId(),
                Objects.requireNonNull(leg.getAsset()),
                Objects.requireNonNull(leg.getQtyDelta()),
                Objects.requireNonNull(leg.getQtyAfter()),
                leg.getBalanceVersion(),
                other.txId(),
                other.entryType(),
                other.refType(),
                other.refId(),
                Objects.requireNonNull(leg.getOccurredAt()));
    }

    private static ProjectionEvent toEvent(ReplayRow row) {
        return new ProjectionEvent(
                Objects.requireNonNull(row.getUserId()),
                Objects.requireNonNull(row.getAsset()),
                Objects.requireNonNull(row.getQtyDelta()),
                Objects.requireNonNull(row.getQtyAfter()),
                row.getBalanceVersion(),
                Objects.requireNonNull(row.getTxId()),
                Objects.requireNonNull(row.getEntryType()),
                row.getRefType(),
                row.getRefId(),
                Objects.requireNonNull(row.getOccurredAt()));
    }
}
