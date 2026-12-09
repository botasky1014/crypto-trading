package com.cryptotrading.strategy.strategy;

import static org.assertj.core.api.Assertions.assertThat;

import com.cryptotrading.strategy.model.dto.BarData;
import com.cryptotrading.strategy.model.dto.OrderUpdate;
import com.cryptotrading.strategy.model.dto.PairRules;
import com.cryptotrading.strategy.model.dto.RunningInstance;
import com.cryptotrading.strategy.model.dto.SignalDraft;
import com.cryptotrading.strategy.model.enums.BarTimeframe;
import com.cryptotrading.strategy.model.enums.StrategyType;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

class MaCrossLogicTest {

    static final Instant T0 = Instant.parse("2026-12-09T10:00:00Z");
    static final String PARAMS = "{\"timeframe\":\"1m\",\"fastPeriod\":2,\"slowPeriod\":3,\"amount\":\"25\"}";

    /**
     * Fast SMA(2) and slow SMA(3) of 1m closes. Flat at 10 until bar 4 (13): fast 11.5 > slow 11 after being equal, a
     * cross up. Bar 6 (7): fast 10 < slow 11 after 13 >= 12, a cross down. Bar 7 (7): no cross.
     */
    static final String[] CLOSES = {"10", "10", "10", "10", "13", "13", "7", "7", "7"};

    final List<SignalDraft> emitted = new ArrayList<>();
    Instant now = T0;

    final StrategyContext context = new StrategyContext() {
        @Override
        public Instant now() {
            return now;
        }

        @Override
        public String emit(SignalDraft signal) {
            emitted.add(signal);
            return SignalIds.of(7, signal.triggeredAt(), signal.action());
        }

        @Override
        public Optional<PairRules> pairRules(String symbol) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Optional<BigDecimal> lastPrice(String symbol) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Map<String, String> orderStatuses(Collection<String> signalIds) {
            throw new UnsupportedOperationException();
        }
    };

    MaCrossLogic logic(@Nullable String state) {
        return logic(PARAMS, 1, state);
    }

    MaCrossLogic logic(String params, long version, @Nullable String state) {
        return (MaCrossLogic) new MaCrossLogicFactory()
                .create(
                        new RunningInstance(7, "alice", StrategyType.MA_CROSS, "BTC/USD", params, version, T0),
                        state,
                        context);
    }

    static Instant start(int index) {
        return T0.plus(Duration.ofMinutes(index));
    }

    static BarData bar(int index, String close) {
        BigDecimal value = new BigDecimal(close);
        return new BarData("BTC/USD", BarTimeframe.M1, start(index), value, value, value, value, BigDecimal.ONE);
    }

    /** Bar {@code index} as it arrives live: when it starts (the previous bar has just closed). */
    void live(MaCrossLogic logic, int index) {
        now = start(index).plusSeconds(1);
        logic.onBar(bar(index, CLOSES[index]));
    }

    static OrderUpdate order(@Nullable String key, String side, String status, String filledQty) {
        return new OrderUpdate(
                "OrderFilled",
                1,
                "ct-1",
                "alice",
                "BTC/USD",
                side,
                "MARKET",
                "STRATEGY",
                status,
                new BigDecimal(filledQty),
                null,
                null,
                T0,
                key);
    }

    @Test
    void decidesOnlyWhenTheCrossingBarHasClosed() {
        MaCrossLogic logic = logic(null);
        for (int i = 0; i <= 4; i++) {
            live(logic, i);
        }
        // Bar 4 (13) is still open: deciding now would use a close that can still change.
        assertThat(emitted).isEmpty();

        live(logic, 5);

        assertThat(emitted).singleElement().satisfies(signal -> {
            assertThat(signal.action()).isEqualTo("BUY");
            assertThat(signal.side()).isEqualTo("BUY");
            assertThat(signal.orderType()).isEqualTo("MARKET");
            assertThat(signal.notional()).isEqualByComparingTo("25");
            assertThat(signal.qty()).isNull();
            assertThat(signal.triggeredAt()).isEqualTo(start(5));
            assertThat(signal.reason()).contains("above", "SMA(2)=11.5", "SMA(3)=11");
        });

        // The cross down (bar 6) has nothing to sell: no position of its own.
        for (int i = 6; i < CLOSES.length; i++) {
            live(logic, i);
        }
        assertThat(emitted).hasSize(1);
    }

    @Test
    void updatesOfTheOpenBarAndRepeatedBarsDoNotDecideTwice() {
        MaCrossLogic logic = logic(null);
        for (int i = 0; i <= 3; i++) {
            live(logic, i);
        }
        // Partial updates of bar 4: only its last close counts.
        now = start(4).plusSeconds(10);
        logic.onBar(bar(4, "9"));
        logic.onBar(bar(4, "13"));
        live(logic, 5);
        // Bar 5 again, and older bars (a replay, a takeover catch-up): ignored.
        logic.onBar(bar(5, "13"));
        logic.onBar(bar(4, "13"));
        logic.onBar(bar(3, "10"));
        live(logic, 5);

        assertThat(emitted).singleElement().extracting(SignalDraft::triggeredAt).isEqualTo(start(5));

        // A restart from the snapshot sees bar 5 again: no new decision.
        MaCrossLogic restarted = logic(logic.state());
        restarted.onBar(bar(4, "13"));
        restarted.onBar(bar(5, "13"));
        assertThat(emitted).hasSize(1);
    }

    @Test
    void sellsTheWholePositionOfItsOwnFillsOnTheCrossDown() {
        MaCrossLogic logic = logic(null);
        for (int i = 0; i <= 5; i++) {
            live(logic, i);
        }
        String buy = SignalIds.of(7, start(5), "BUY");
        logic.onOrder(order(buy, "BUY", "PARTIALLY_FILLED", "0.001"));
        logic.onOrder(order(buy, "BUY", "FILLED", "0.0023"));
        // Repeated and late events change nothing; other orders (manual, other instances) are not its own.
        logic.onOrder(order(buy, "BUY", "PARTIALLY_FILLED", "0.001"));
        logic.onOrder(order(buy, "BUY", "FILLED", "0.0023"));
        logic.onOrder(order(null, "BUY", "FILLED", "1"));
        logic.onOrder(order(SignalIds.of(8, start(5), "BUY"), "BUY", "FILLED", "1"));
        assertThat(logic.position()).isEqualByComparingTo("0.0023");

        live(logic, 6);
        live(logic, 7);

        assertThat(emitted).hasSize(2);
        assertThat(emitted.get(1)).satisfies(signal -> {
            assertThat(signal.action()).isEqualTo("SELL");
            assertThat(signal.side()).isEqualTo("SELL");
            assertThat(signal.qty()).isEqualByComparingTo("0.0023");
            assertThat(signal.notional()).isNull();
            assertThat(signal.triggeredAt()).isEqualTo(start(7));
        });

        String sell = SignalIds.of(7, start(7), "SELL");
        logic.onOrder(order(sell, "SELL", "FILLED", "0.0023"));
        assertThat(logic.position()).isEqualByComparingTo("0");
        assertThat(logic.snapshot().pending()).isEmpty();
    }

    @Test
    void thePositionAndOpenOrdersSurviveARestart() {
        MaCrossLogic logic = logic(null);
        for (int i = 0; i <= 5; i++) {
            live(logic, i);
        }
        String buy = SignalIds.of(7, start(5), "BUY");
        logic.onOrder(order(buy, "BUY", "PARTIALLY_FILLED", "0.001"));

        MaCrossLogic restarted = logic(logic.state());
        restarted.onOrder(order(buy, "BUY", "FILLED", "0.002"));

        assertThat(restarted.position()).isEqualByComparingTo("0.002");
    }

    @Test
    void warmUpBarsAndBarsOfAPauseDecideNothing() {
        // Warm-up: the history before the start contains the cross; it is only used for the averages.
        now = start(9);
        MaCrossLogic logic = logic(null);
        for (int i = 0; i <= 8; i++) {
            logic.onBar(bar(i, CLOSES[i]));
        }
        assertThat(emitted).isEmpty();

        // Paused and started again (new row version): the bars of the pause decide nothing either.
        now = start(0);
        MaCrossLogic first = logic(null);
        for (int i = 0; i <= 3; i++) {
            live(first, i);
        }
        String state = first.state();
        now = start(30);
        MaCrossLogic resumed = logic(PARAMS, 2, state);
        for (int i = 4; i <= 6; i++) {
            resumed.onBar(bar(i, CLOSES[i]));
        }
        assertThat(emitted).isEmpty();
    }

    @Test
    void aCrossTooLongAgoIsNotActedOn() {
        MaCrossLogic logic = logic(null);
        for (int i = 0; i <= 4; i++) {
            live(logic, i);
        }
        // Bar 5 arrives only much later (the catch-up after an outage): bar 4 closed 10 minutes ago.
        now = start(15);
        logic.onBar(bar(5, "13"));

        assertThat(emitted).isEmpty();
    }

    @Test
    void theTimerClosesTheLastBarWhenNoNextBarComes() {
        MaCrossLogic logic = logic(null);
        for (int i = 0; i <= 4; i++) {
            live(logic, i);
        }
        Instant wakeUp = logic.nextWakeUp();
        assertThat(wakeUp).isEqualTo(start(5).plus(MaCrossLogic.CLOSE_GRACE));

        now = wakeUp;
        logic.onTimer(now);

        assertThat(emitted).singleElement().extracting(SignalDraft::triggeredAt).isEqualTo(start(5));
        // A late bar 4 update after that changes nothing.
        logic.onBar(bar(4, "13"));
        live(logic, 5);
        assertThat(emitted).hasSize(1);
    }

    @Test
    void changedBarParametersStartOverWithWarmUpBars() {
        MaCrossLogic logic = logic(null);
        for (int i = 0; i <= 3; i++) {
            live(logic, i);
        }
        String state = logic.state();

        MaCrossLogic sameBars = logic(PARAMS.replace("\"25\"", "\"50\""), 2, state);
        MaCrossLogic otherBars = logic(PARAMS.replace("\"slowPeriod\":3", "\"slowPeriod\":4"), 2, state);

        assertThat(sameBars.resumeFrom(start(3))).isEqualTo(start(3));
        assertThat(otherBars.resumeFrom(start(3))).isNull();
        assertThat(otherBars.warmupBars()).isEqualTo(6);
    }
}
