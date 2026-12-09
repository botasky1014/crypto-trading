package com.cryptotrading.strategy.strategy;

import static org.assertj.core.api.Assertions.assertThat;

import com.cryptotrading.strategy.config.StrategyProperties;
import com.cryptotrading.strategy.model.dto.OrderUpdate;
import com.cryptotrading.strategy.model.dto.PairRules;
import com.cryptotrading.strategy.model.dto.RunningInstance;
import com.cryptotrading.strategy.model.dto.SignalDraft;
import com.cryptotrading.strategy.model.enums.StrategyType;
import com.cryptotrading.strategy.strategy.GridState.Phase;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

class GridLogicTest {

    static final Instant T0 = Instant.parse("2026-12-09T10:00:00Z");
    static final String USER = "user-1";
    /** Levels 40000, 42000, 44000, 46000, 48000, 50000. */
    static final String PARAMS =
            "{\"lowerPrice\":\"40000\",\"upperPrice\":\"50000\",\"gridCount\":5,\"qtyPerGrid\":\"0.001\"}";

    Instant now = T0;

    @Nullable
    BigDecimal price = new BigDecimal("44500");

    final Map<String, String> statuses = new HashMap<>();
    final List<SignalDraft> emitted = new ArrayList<>();
    final List<String> ids = new ArrayList<>();
    long orderIds = 100;

    final StrategyContext context = new StrategyContext() {
        @Override
        public Instant now() {
            return now;
        }

        @Override
        public String emit(SignalDraft signal) {
            emitted.add(signal);
            String id = SignalIds.of(7, Objects.requireNonNull(signal.key()));
            ids.add(id);
            return id;
        }

        @Override
        public Optional<PairRules> pairRules(String symbol) {
            return Optional.of(new PairRules(
                    symbol, new BigDecimal("0.0001"), new BigDecimal("0.000001"), new BigDecimal("0.01"), null));
        }

        @Override
        public Optional<BigDecimal> lastPrice(String symbol) {
            return Optional.ofNullable(price);
        }

        @Override
        public Map<String, String> orderStatuses(Collection<String> signalIds) {
            Map<String, String> found = new HashMap<>(statuses);
            found.keySet().retainAll(signalIds);
            return found;
        }
    };

    GridLogic logic(String params, Instant startedAt, @Nullable String state) {
        StrategyProperties properties = new StrategyProperties();
        properties.getGrid().setBatchSize(2);
        return (GridLogic) new GridLogicFactory(properties)
                .create(
                        new RunningInstance(7, USER, StrategyType.GRID, "BTC/USD", params, 1, startedAt),
                        state,
                        context);
    }

    void tick(GridLogic logic) {
        Instant wake = logic.nextWakeUp();
        if (wake.isAfter(now)) {
            now = wake;
        }
        logic.onTimer(now);
    }

    OrderUpdate update(String signalId, String status, String filled) {
        return new OrderUpdate(
                "FILLED".equals(status) ? "OrderFilled" : "OrderCanceled",
                orderIds++,
                "ct-" + orderIds,
                USER,
                "BTC/USD",
                "BUY",
                "LIMIT",
                "STRATEGY",
                status,
                new BigDecimal(filled),
                null,
                null,
                now,
                signalId);
    }

    static String describe(SignalDraft signal) {
        return signal.side() + " " + Objects.requireNonNull(signal.qty()).toPlainString() + " @ "
                + Objects.requireNonNull(signal.limitPrice()).toPlainString();
    }

    @Test
    void levelsAreEvenAndRoundedDownToThePriceIncrement() {
        GridParams params = new GridParams(new BigDecimal("100"), new BigDecimal("101"), 3, new BigDecimal("1"));
        assertThat(GridLogic.levels(params, new BigDecimal("0.01")))
                .extracting(BigDecimal::toPlainString)
                .containsExactly("100", "100.33", "100.66", "101");
    }

    @Test
    void startBuysBelowThePriceOnlyInBatchesNearestFirst() {
        GridLogic logic = logic(PARAMS, T0, null);

        tick(logic);

        // Three levels below 44500; a batch of two, the nearest first.
        assertThat(emitted)
                .extracting(GridLogicTest::describe)
                .containsExactly("BUY 0.001 @ 44000", "BUY 0.001 @ 42000");
        assertThat(emitted).allSatisfy(signal -> {
            assertThat(signal.orderType()).isEqualTo("LIMIT");
            assertThat(signal.triggeredAt()).isEqualTo(T0);
        });
        assertThat(logic.nextWakeUp()).isEqualTo(T0.plus(Duration.ofMinutes(1)));

        tick(logic);

        assertThat(emitted).extracting(GridLogicTest::describe).last().isEqualTo("BUY 0.001 @ 40000");
        assertThat(logic.snapshot().cells())
                .extracting(GridState.Cell::phase)
                .containsExactly(Phase.BUY_OPEN, Phase.BUY_OPEN, Phase.BUY_OPEN, Phase.IDLE, Phase.IDLE);
        assertThat(ids).doesNotHaveDuplicates();
    }

    @Test
    void aFilledBuySellsOneLevelUpAndAFilledSellBuysBack() {
        GridLogic logic = logic(PARAMS, T0, null);
        tick(logic);
        String buy = ids.getFirst();

        now = now.plusSeconds(10);
        logic.onOrder(update(buy, "PARTIALLY_FILLED", "0.0005"));
        logic.onOrder(update(buy, "FILLED", "0.001"));
        assertThat(logic.nextWakeUp()).isEqualTo(now);
        tick(logic);
        // The batch of this minute is used up: the sell goes with the next one, before the last buy (nearer).
        assertThat(emitted).hasSize(2);
        tick(logic);

        assertThat(now).isEqualTo(T0.plus(Duration.ofMinutes(1)));
        assertThat(emitted)
                .extracting(GridLogicTest::describe)
                .containsExactly("BUY 0.001 @ 44000", "BUY 0.001 @ 42000", "SELL 0.001 @ 46000", "BUY 0.001 @ 40000");
        String sell = ids.get(2);

        now = now.plusSeconds(70);
        logic.onOrder(update(sell, "FILLED", "0.001"));
        tick(logic);

        assertThat(emitted).extracting(GridLogicTest::describe).last().isEqualTo("BUY 0.001 @ 44000");
        // A new order of the same cell and side is a new signal.
        assertThat(ids).doesNotHaveDuplicates();
    }

    @Test
    void aRejectedOrderIsPlacedAgainLaterAsANewSignal() {
        GridLogic logic = logic(PARAMS, T0, null);
        tick(logic);
        String buy = ids.getFirst();

        statuses.put(buy, "REJECTED_LOCAL");
        tick(logic); // T0 + 1 min: the status is read, the third buy placed

        assertThat(now).isEqualTo(T0.plus(Duration.ofMinutes(1)));
        assertThat(logic.snapshot().cells().get(2).phase()).isEqualTo(Phase.BUY_WAIT);
        assertThat(logic.snapshot().cells().get(2).retryAt()).isEqualTo(now.plus(Duration.ofMinutes(5)));
        int before = emitted.size();
        while (emitted.size() == before) {
            tick(logic);
        }

        assertThat(now).isEqualTo(T0.plus(Duration.ofMinutes(6)));
        assertThat(emitted).extracting(GridLogicTest::describe).last().isEqualTo("BUY 0.001 @ 44000");
        assertThat(ids.getLast()).isNotEqualTo(buy);
    }

    @Test
    void aStatusMissedByTheEventsIsReadFromTheSignals() {
        GridLogic logic = logic(PARAMS, T0, null);
        tick(logic);

        statuses.put(ids.getFirst(), "FILLED");
        now = now.plus(Duration.ofMinutes(1));
        tick(logic);

        assertThat(emitted).extracting(GridLogicTest::describe).contains("SELL 0.001 @ 46000");
    }

    @Test
    void theGridIsLaidOutOnceThePriceIsWithinIt() {
        price = new BigDecimal("39000");
        GridLogic logic = logic(PARAMS, T0, null);

        tick(logic);
        assertThat(emitted).isEmpty();
        assertThat(logic.snapshot().levels()).isNull();

        price = new BigDecimal("40500");
        tick(logic);
        assertThat(emitted).extracting(GridLogicTest::describe).containsExactly("BUY 0.001 @ 40000");
    }

    @Test
    void nothingIsPlacedWhileThePriceIsOutsideTheGrid() {
        GridLogic logic = logic(PARAMS, T0, null);
        tick(logic);
        logic.onOrder(update(ids.getFirst(), "FILLED", "0.001"));

        price = new BigDecimal("50500");
        tick(logic);
        tick(logic);
        assertThat(emitted).extracting(GridLogicTest::describe).noneMatch(order -> order.startsWith("SELL"));

        price = new BigDecimal("45500");
        tick(logic);
        assertThat(emitted)
                .extracting(GridLogicTest::describe)
                .containsExactly("BUY 0.001 @ 44000", "BUY 0.001 @ 42000", "SELL 0.001 @ 46000", "BUY 0.001 @ 40000");
    }

    @Test
    void aTakeoverDecidesTheSameSignalsAgain() {
        GridLogic first = logic(PARAMS, T0, null);
        String before = first.state();
        tick(first);
        List<String> placed = List.copyOf(ids);

        // The owner died after storing the signals and before its snapshot: the next owner takes the same decisions.
        now = T0;
        GridLogic second = logic(PARAMS, T0, before);
        tick(second);

        assertThat(ids.subList(placed.size(), ids.size())).isEqualTo(placed);
    }

    @Test
    void aStartAfterAPauseResumesTheCells() {
        GridLogic logic = logic(PARAMS, T0, null);
        tick(logic);
        now = now.plus(Duration.ofMinutes(1));
        tick(logic);
        // Cell 2 (44000) bought and its sell is open; cell 1 (42000) is still buying.
        logic.onOrder(update(ids.getFirst(), "FILLED", "0.001"));
        tick(logic);
        String sell = ids.getLast();
        String buy42 = ids.get(1);
        String paused = logic.state();

        // Paused: the job canceled both orders. Started again an hour later, the price now 42500.
        statuses.put(sell, "CANCELED");
        statuses.put(buy42, "CANCELED");
        emitted.clear();
        now = now.plus(Duration.ofHours(1));
        price = new BigDecimal("42500");
        Instant restarted = now;
        GridLogic resumed = logic(PARAMS, restarted, paused);
        tick(resumed);

        // The sell again, and the buy at 42000 (below 42500) again, both at once; 40000 is still open.
        assertThat(emitted)
                .extracting(GridLogicTest::describe)
                .containsExactlyInAnyOrder("SELL 0.001 @ 46000", "BUY 0.001 @ 42000");
        assertThat(resumed.snapshot().anchor()).isEqualTo(restarted);
        assertThat(ids).doesNotHaveDuplicates();
    }

    @Test
    void editedParametersLayOutANewGrid() {
        GridLogic logic = logic(PARAMS, T0, null);
        tick(logic);
        String paused = logic.state();
        emitted.clear();

        now = now.plus(Duration.ofHours(1));
        GridLogic edited = logic(
                "{\"lowerPrice\":\"43000\",\"upperPrice\":\"47000\",\"gridCount\":2,\"qtyPerGrid\":\"0.002\"}",
                now,
                paused);
        tick(edited);

        assertThat(emitted).extracting(GridLogicTest::describe).containsExactly("BUY 0.002 @ 43000");
        assertThat(edited.snapshot().levels())
                .extracting(BigDecimal::toPlainString)
                .containsExactly("43000", "45000", "47000");
    }
}
