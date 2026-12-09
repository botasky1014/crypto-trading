package com.cryptotrading.strategy.strategy;

import com.cryptotrading.common.core.money.Decimals;
import com.cryptotrading.strategy.model.dto.OrderUpdate;
import com.cryptotrading.strategy.model.dto.PairRules;
import com.cryptotrading.strategy.model.dto.SignalDraft;
import com.cryptotrading.strategy.model.enums.BarTimeframe;
import com.cryptotrading.strategy.strategy.GridState.Cell;
import com.cryptotrading.strategy.strategy.GridState.Phase;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Grid trading (design.md 5.7.1, P7-T08). Levels {@code lower + i x (upper - lower) / gridCount}, i = 0..gridCount,
 * rounded down to the pair's price increment; cell j lies between level j and j + 1. When laid out, every cell whose
 * lower level is below the last price ({@code md:last}) gets a GTC limit buy of {@code qtyPerGrid} at that level; the
 * cells above stay idle (only USD is used). A filled buy of cell j is followed by a sell of the bought quantity at
 * level j + 1, a filled sell by a buy at level j again.
 *
 * <ul>
 *   <li>Order statuses come from the order events and, for those missed (a takeover, a pause), from the signal table
 *       at every timer. An order rejected, expired or canceled (or skipped by the executor) is placed again after
 *       {@code retryAfter}, as a new signal, with a warning; a partly filled buy is followed by a sell of the part.
 *   <li>Nothing is placed while the last price is outside [lower, upper]; open orders stay and waiting ones are placed
 *       once the price is back. A grid is laid out (or resumed) only once the price is within it.
 *   <li>At most {@code batchSize} orders per {@code batchInterval}, so the first orders of a grid stay within the
 *       user's token bucket and risk R05.
 *   <li>A start after a pause with the same parameters resumes the cells (cells holding coin sell again, cells holding
 *       USD buy again only below the current price); the open orders were canceled while paused
 *       (job/InactiveOrdersCancelJob). Edited parameters lay out a new grid; coin bought before stays in the balance.
 * </ul>
 *
 * <p>Signal ids come from the cell, its side, the start and the cell's previous signal (the {@link SignalDraft#key()}),
 * so the same decision taken again after a takeover is stored once.
 */
final class GridLogic implements StrategyLogic {

    private static final Logger log = LoggerFactory.getLogger(GridLogic.class);

    /** When the pair rules or the last price cannot be read for the layout. */
    static final Duration RETRY = Duration.ofMinutes(1);

    static final String BUY = "BUY";
    static final String SELL = "SELL";
    static final String FILLED = "FILLED";

    /** Final statuses of a signal's order (order's, plus the executor's SKIPPED / INVALID). */
    static final Set<String> FINAL =
            Set.of(FILLED, "CANCELED", "EXPIRED", "REJECTED", "REJECTED_LOCAL", "SKIPPED", "INVALID");

    /** {@code strategy.grid.*}. */
    record Settings(Duration retryAfter, int batchSize, Duration batchInterval) {}

    private final long instanceId;
    private final String symbol;
    private final Instant startedAt;
    private final GridParams params;
    private final Settings settings;
    private final StrategyContext context;

    private @Nullable Instant anchor;
    private @Nullable List<BigDecimal> levels;
    private final List<Cell> cells;
    private Instant windowStart;
    private int placedInWindow;
    private Instant wakeAt;
    private @Nullable Boolean inRange;

    /** @param prior the last snapshot; a grid of other parameters is laid out again */
    GridLogic(
            long instanceId,
            String symbol,
            Instant startedAt,
            GridParams params,
            Settings settings,
            @Nullable GridState prior,
            StrategyContext context) {
        this.instanceId = instanceId;
        this.symbol = symbol;
        this.startedAt = startedAt;
        this.params = params;
        this.settings = settings;
        this.context = context;
        Instant now = context.now();
        if (prior != null && prior.levels() != null && prior.params().sameAs(params)) {
            anchor = prior.anchor();
            levels = List.copyOf(prior.levels());
            cells = new ArrayList<>(prior.cells());
            windowStart = prior.windowStart();
            placedInWindow = prior.placedInWindow();
            inRange = prior.inRange();
            wakeAt = startedAt.equals(anchor) ? prior.wakeAt() : now;
        } else {
            if (prior != null && prior.cells().stream().anyMatch(cell -> cell.phase() != Phase.IDLE)) {
                log.warn(
                        "Grid instance {}: the parameters changed while paused; a new grid is laid out and coin bought"
                                + " by the previous one stays in the balance",
                        instanceId);
            }
            cells = new ArrayList<>();
            windowStart = now;
            wakeAt = now;
        }
    }

    @Override
    public @Nullable BarTimeframe timeframe() {
        return null;
    }

    @Override
    public Instant nextWakeUp() {
        return wakeAt;
    }

    @Override
    public void onTimer(Instant now) {
        if (now.isBefore(wakeAt)) {
            return;
        }
        wakeAt = now.plus(settings.batchInterval());
        if (!startedAt.equals(anchor)) {
            if (!layOut(now)) {
                wakeAt = now.plus(RETRY);
                return;
            }
        } else {
            reconcile(now, true);
        }
        place(now);
    }

    @Override
    public void onOrder(OrderUpdate update) {
        String key = update.idempotencyKey();
        if (key == null || !FINAL.contains(update.status())) {
            return;
        }
        for (int j = 0; j < cells.size(); j++) {
            Cell cell = cells.get(j);
            if (cell.open() && key.equals(cell.signalId())) {
                Instant now = context.now();
                finish(j, update.status(), update.filledQty(), now, true);
                // The next order of the cell at the next timer, now.
                if (now.isBefore(wakeAt)) {
                    wakeAt = now;
                }
                return;
            }
        }
    }

    /** The first layout of this start, or the resumption of the cells; false when it has to wait. */
    private boolean layOut(Instant now) {
        Optional<PairRules> rules;
        Optional<BigDecimal> price;
        try {
            rules = context.pairRules(symbol);
            price = context.lastPrice(symbol);
        } catch (RuntimeException e) {
            log.warn(
                    "Grid instance {}: market data of {} cannot be read, retried: {}",
                    instanceId,
                    symbol,
                    e.toString());
            return false;
        }
        if (rules.isEmpty()) {
            log.warn("Grid instance {}: {} is not tradable, the grid waits", instanceId, symbol);
            return false;
        }
        if (price.isEmpty()) {
            log.warn("Grid instance {}: no last price of {} yet, the grid waits", instanceId, symbol);
            return false;
        }
        BigDecimal last = price.get();
        if (!params.contains(last)) {
            // Laid out (or resumed) once the price is within the grid: which cells buy depends on it.
            if (!Boolean.FALSE.equals(inRange)) {
                log.info(
                        "Grid instance {}: the price {} is outside [{}, {}]; the grid waits until it is back",
                        instanceId,
                        last.toPlainString(),
                        params.lowerPrice().toPlainString(),
                        params.upperPrice().toPlainString());
            }
            inRange = false;
            return false;
        }
        List<BigDecimal> laid = levels;
        if (laid == null) {
            laid = levels(params, rules.get().priceIncrement());
            levels = laid;
            cells.clear();
            for (int j = 0; j < params.gridCount(); j++) {
                cells.add(Decimals.lt(laid.get(j), last) ? new Cell(Phase.BUY_WAIT, null, null, null) : Cell.IDLE);
            }
            log.info(
                    "Grid instance {}: {} levels from {} to {}; {} buys below the last price {}",
                    instanceId,
                    laid.size(),
                    laid.getFirst().toPlainString(),
                    laid.getLast().toPlainString(),
                    count(Phase.BUY_WAIT),
                    last.toPlainString());
        } else {
            // Orders that ended while paused (canceled, or filled before the cancel) are placed again at once.
            reconcile(now, false);
            for (int j = 0; j < cells.size(); j++) {
                Cell cell = cells.get(j);
                switch (cell.phase()) {
                    case SELL_WAIT -> cells.set(j, new Cell(Phase.SELL_WAIT, cell.signalId(), cell.qty(), null));
                    case IDLE, BUY_WAIT ->
                        cells.set(
                                j,
                                Decimals.lt(laid.get(j), last)
                                        ? new Cell(Phase.BUY_WAIT, cell.signalId(), null, null)
                                        : Cell.IDLE);
                    case BUY_OPEN, SELL_OPEN -> {
                        // Still open (not canceled yet): it goes on as the cell's order.
                    }
                }
            }
            log.info(
                    "Grid instance {} resumed: {} buys and {} sells to place, {} orders still open",
                    instanceId,
                    count(Phase.BUY_WAIT),
                    count(Phase.SELL_WAIT),
                    count(Phase.BUY_OPEN) + count(Phase.SELL_OPEN));
        }
        anchor = startedAt;
        windowStart = now;
        placedInWindow = 0;
        return true;
    }

    /** Final statuses of open orders the events did not bring (from the signal table). */
    private void reconcile(Instant now, boolean delayRetries) {
        Map<String, Integer> open = new HashMap<>();
        for (int j = 0; j < cells.size(); j++) {
            Cell cell = cells.get(j);
            if (cell.open()) {
                open.put(Objects.requireNonNull(cell.signalId()), j);
            }
        }
        if (open.isEmpty()) {
            return;
        }
        Map<String, String> statuses = context.orderStatuses(open.keySet());
        open.forEach((id, j) -> {
            String status = statuses.get(id);
            if (status != null && FINAL.contains(status)) {
                finish(j, status, null, now, delayRetries);
            }
        });
    }

    /** The open order of cell j ended; filled is its filled quantity when known (from an order event). */
    private void finish(int j, String status, @Nullable BigDecimal filled, Instant now, boolean delayRetries) {
        Cell cell = cells.get(j);
        boolean buy = cell.phase() == Phase.BUY_OPEN;
        String id = cell.signalId();
        BigDecimal done = filled == null ? BigDecimal.ZERO : filled;
        BigDecimal sold = cell.qty() == null ? params.qtyPerGrid() : cell.qty();
        if (FILLED.equals(status)) {
            if (buy) {
                BigDecimal bought = Decimals.isPositive(done) ? done : params.qtyPerGrid();
                cells.set(j, new Cell(Phase.SELL_WAIT, id, bought, null));
                log.info(
                        "Grid instance {}: buy of cell {} filled ({} at {}); selling at {}",
                        instanceId,
                        j,
                        bought.toPlainString(),
                        level(j).toPlainString(),
                        level(j + 1).toPlainString());
            } else {
                cells.set(j, new Cell(Phase.BUY_WAIT, id, null, null));
                log.info(
                        "Grid instance {}: sell of cell {} filled ({} at {}); buying at {}",
                        instanceId,
                        j,
                        sold.toPlainString(),
                        level(j + 1).toPlainString(),
                        level(j).toPlainString());
            }
            return;
        }
        Instant retryAt = delayRetries ? now.plus(settings.retryAfter()) : null;
        Cell next;
        if (buy) {
            // A partly filled buy: the part is sold; otherwise the buy is placed again.
            next = Decimals.isPositive(done)
                    ? new Cell(Phase.SELL_WAIT, id, done, null)
                    : new Cell(Phase.BUY_WAIT, id, null, retryAt);
        } else {
            BigDecimal left = sold.subtract(done);
            next = Decimals.isPositive(left)
                    ? new Cell(Phase.SELL_WAIT, id, left, retryAt)
                    : new Cell(Phase.BUY_WAIT, id, null, null);
        }
        cells.set(j, next);
        log.warn(
                "Grid instance {}: {} order of cell {} (signal {}) ended {} with {} filled; next: {} {}",
                instanceId,
                buy ? BUY : SELL,
                j,
                id,
                status,
                done.toPlainString(),
                next.phase(),
                retryAt == null ? "now" : "at " + retryAt);
    }

    /** Places waiting orders while the price is within the grid, at most the batch size per window. */
    private void place(Instant now) {
        Optional<BigDecimal> price;
        try {
            price = context.lastPrice(symbol);
        } catch (RuntimeException e) {
            log.warn("Grid instance {}: the last price of {} cannot be read: {}", instanceId, symbol, e.toString());
            return;
        }
        if (price.isEmpty()) {
            return;
        }
        BigDecimal last = price.get();
        boolean within = params.contains(last);
        Boolean before = inRange;
        if (before == null ? !within : before != within) {
            if (within) {
                log.info("Grid instance {}: the price {} is back in the grid", instanceId, last.toPlainString());
            } else {
                log.info(
                        "Grid instance {}: the price {} is outside [{}, {}]; no new orders until it is back",
                        instanceId,
                        last.toPlainString(),
                        params.lowerPrice().toPlainString(),
                        params.upperPrice().toPlainString());
            }
        }
        inRange = within;
        if (!within) {
            return;
        }
        if (!now.isBefore(windowStart.plus(settings.batchInterval()))) {
            windowStart = now;
            placedInWindow = 0;
        }
        List<Integer> ready = new ArrayList<>();
        for (int j = 0; j < cells.size(); j++) {
            Cell cell = cells.get(j);
            Instant retryAt = cell.retryAt();
            if (cell.waiting() && (retryAt == null || !now.isBefore(retryAt))) {
                ready.add(j);
            }
        }
        // Nearest to the price first.
        ready.sort(Comparator.comparing(j -> orderPrice(j).subtract(last).abs()));
        int placed = 0;
        for (int j : ready) {
            if (placedInWindow >= settings.batchSize()) {
                break;
            }
            emit(j, now);
            placedInWindow++;
            placed++;
        }
        Instant next = wakeAt;
        if (placed < ready.size()) {
            Instant windowEnd = windowStart.plus(settings.batchInterval());
            next = windowEnd.isBefore(next) ? windowEnd : next;
        }
        for (Cell cell : cells) {
            Instant retryAt = cell.retryAt();
            if (cell.waiting() && retryAt != null && retryAt.isAfter(now) && retryAt.isBefore(next)) {
                next = retryAt;
            }
        }
        wakeAt = next;
    }

    private void emit(int j, Instant now) {
        Cell cell = cells.get(j);
        boolean buy = cell.phase() == Phase.BUY_WAIT;
        String side = buy ? BUY : SELL;
        int level = buy ? j : j + 1;
        BigDecimal price = level(level);
        BigDecimal qty = buy ? params.qtyPerGrid() : Objects.requireNonNull(cell.qty());
        String previous = cell.signalId();
        String key = "grid:" + anchor + ":" + j + ":" + side + ":" + (previous == null ? "start" : previous);
        String reason = "grid " + side.toLowerCase(Locale.ROOT) + " at level " + level + " of cell " + j;
        String id = context.emit(new SignalDraft(side, side, "LIMIT", qty, null, price, reason, now, key));
        cells.set(j, new Cell(buy ? Phase.BUY_OPEN : Phase.SELL_OPEN, id, buy ? null : qty, null));
    }

    private BigDecimal orderPrice(int j) {
        return level(cells.get(j).phase() == Phase.BUY_WAIT ? j : j + 1);
    }

    private BigDecimal level(int i) {
        return Objects.requireNonNull(levels, "levels").get(i);
    }

    private long count(Phase phase) {
        return cells.stream().filter(cell -> cell.phase() == phase).count();
    }

    /** Level prices, lowest first, rounded down to the price increment (the step is at least one increment). */
    static List<BigDecimal> levels(GridParams params, BigDecimal priceIncrement) {
        BigDecimal span = params.upperPrice().subtract(params.lowerPrice());
        BigDecimal count = BigDecimal.valueOf(params.gridCount());
        List<BigDecimal> levels = new ArrayList<>();
        for (int i = 0; i <= params.gridCount(); i++) {
            BigDecimal exact =
                    params.lowerPrice().add(span.multiply(BigDecimal.valueOf(i)).divide(count, 18, RoundingMode.DOWN));
            levels.add(Decimals.roundDown(exact, priceIncrement).stripTrailingZeros());
        }
        return List.copyOf(levels);
    }

    @Override
    public String state() {
        return MaCrossLogicFactory.JSON.writeValueAsString(snapshot());
    }

    GridState snapshot() {
        return new GridState(anchor, params, levels, List.copyOf(cells), windowStart, placedInWindow, wakeAt, inRange);
    }
}
