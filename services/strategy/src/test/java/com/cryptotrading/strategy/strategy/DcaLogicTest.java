package com.cryptotrading.strategy.strategy;

import static org.assertj.core.api.Assertions.assertThat;

import com.cryptotrading.strategy.model.dto.PairRules;
import com.cryptotrading.strategy.model.dto.RunningInstance;
import com.cryptotrading.strategy.model.dto.SignalDraft;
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
import org.springframework.dao.QueryTimeoutException;

class DcaLogicTest {

    static final Instant T0 = Instant.parse("2026-12-09T10:07:13Z");
    static final Duration HOUR = Duration.ofHours(1);

    final List<SignalDraft> emitted = new ArrayList<>();

    @Nullable
    String minNotional = "10";

    boolean tradable = true;
    boolean redisDown;

    final StrategyContext context = new StrategyContext() {
        @Override
        public Instant now() {
            throw new UnsupportedOperationException("the DCA logic is given the time");
        }

        @Override
        public String emit(SignalDraft signal) {
            emitted.add(signal);
            return SignalIds.of(7, signal.triggeredAt(), signal.action());
        }

        @Override
        public Optional<PairRules> pairRules(String symbol) {
            if (redisDown) {
                throw new QueryTimeoutException("Redis command timed out");
            }
            BigDecimal min = minNotional == null ? null : new BigDecimal(minNotional);
            return tradable
                    ? Optional.of(new PairRules(
                            symbol, new BigDecimal("0.0001"), new BigDecimal("0.000001"), new BigDecimal("0.01"), min))
                    : Optional.empty();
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

    DcaLogic logic(String interval, Instant startedAt, @Nullable String state) {
        return (DcaLogic) new DcaLogicFactory()
                .create(
                        new RunningInstance(
                                7,
                                "alice",
                                StrategyType.DCA,
                                "BTC/USD",
                                "{\"interval\":\"" + interval + "\",\"amount\":\"25\"}",
                                1,
                                startedAt),
                        state,
                        context);
    }

    /** What the runner does: call the logic once its wake-up time is reached. */
    static void fire(DcaLogic logic, Instant now) {
        Instant wake = logic.nextWakeUp();
        if (wake != null && !now.isBefore(wake)) {
            logic.onTimer(now);
        }
    }

    List<Instant> buys() {
        return emitted.stream().map(SignalDraft::triggeredAt).toList();
    }

    @Test
    void buysAtTheStartAndThenEveryInterval() {
        DcaLogic logic = logic("1h", T0, null);
        assertThat(logic.nextWakeUp()).isEqualTo(T0);

        fire(logic, T0.plusSeconds(3));
        fire(logic, T0.plus(Duration.ofMinutes(30)));
        fire(logic, T0.plus(HOUR).plusMillis(5));
        fire(logic, T0.plus(HOUR.multipliedBy(2)).plusSeconds(1));

        assertThat(buys()).containsExactly(T0, T0.plus(HOUR), T0.plus(HOUR.multipliedBy(2)));
        assertThat(emitted.getFirst()).satisfies(signal -> {
            assertThat(signal.action()).isEqualTo("BUY");
            assertThat(signal.side()).isEqualTo("BUY");
            assertThat(signal.orderType()).isEqualTo("MARKET");
            assertThat(signal.notional()).isEqualByComparingTo("25");
            assertThat(signal.qty()).isNull();
            assertThat(signal.reason()).isEqualTo("scheduled buy every 1h");
        });
        assertThat(logic.nextWakeUp()).isEqualTo(T0.plus(HOUR.multipliedBy(3)));
    }

    @Test
    void severalMissedBuysAreMadeUpForOnce() {
        DcaLogic logic = logic("1h", T0, null);
        fire(logic, T0);

        // Down from T0 + 1h to T0 + 5h30m: buys at +1h ... +5h were due.
        Instant late = T0.plus(Duration.ofMinutes(330));
        fire(logic, late);
        fire(logic, late.plusSeconds(1));

        assertThat(buys()).containsExactly(T0, T0.plus(HOUR.multipliedBy(5)));
        assertThat(emitted.getLast().reason()).isEqualTo("scheduled buy every 1h (once for 5 due buys missed)");
        assertThat(logic.nextWakeUp()).isEqualTo(T0.plus(HOUR.multipliedBy(6)));
    }

    @Test
    void aTakeoverContinuesTheScheduleAndMakesUpOnce() {
        DcaLogic logic = logic("1d", T0, null);
        fire(logic, T0);
        String snapshot = logic.state();

        // Taken over three days later from the snapshot: one buy, for the latest due time.
        DcaLogic taken = logic("1d", T0, snapshot);
        assertThat(taken.nextWakeUp()).isEqualTo(T0.plus(Duration.ofDays(1)));
        fire(taken, T0.plus(Duration.ofDays(3)).plusSeconds(20));
        assertThat(buys()).containsExactly(T0, T0.plus(Duration.ofDays(3)));

        // A former owner that has not stopped yet decides the same buy: the same signal id.
        DcaLogic former = logic("1d", T0, snapshot);
        fire(former, T0.plus(Duration.ofDays(3)).plusSeconds(25));
        assertThat(SignalIds.of(7, emitted.get(2).triggeredAt(), "BUY"))
                .isEqualTo(SignalIds.of(7, emitted.get(1).triggeredAt(), "BUY"));
    }

    @Test
    void aStartAfterAPauseBeginsANewScheduleWithoutBuyingForThePause() {
        DcaLogic logic = logic("1h", T0, null);
        fire(logic, T0);
        String snapshot = logic.state();

        // Paused for a day, started again: the new start time.
        Instant restarted = T0.plus(Duration.ofHours(26)).plusSeconds(41);
        DcaLogic again = logic("1h", restarted, snapshot);
        assertThat(again.nextWakeUp()).isEqualTo(restarted);
        fire(again, restarted.plusSeconds(2));
        fire(again, restarted.plus(HOUR));

        assertThat(buys()).containsExactly(T0, restarted, restarted.plus(HOUR));
        assertThat(emitted.get(1).reason()).isEqualTo("scheduled buy every 1h");
    }

    @Test
    void aWeeklyScheduleIsSevenDays() {
        DcaLogic logic = logic("1w", T0, null);
        fire(logic, T0);
        fire(logic, T0.plus(Duration.ofDays(6)));
        fire(logic, T0.plus(Duration.ofDays(7)));

        assertThat(buys()).containsExactly(T0, T0.plus(Duration.ofDays(7)));
    }

    @Test
    void aBuyBelowTheCurrentMinimumIsSkipped() {
        DcaLogic logic = logic("1h", T0, null);
        // The minimum rose to 30 USD after the instance was created with 25.
        minNotional = "30";
        fire(logic, T0);
        assertThat(emitted).isEmpty();
        assertThat(logic.nextWakeUp()).isEqualTo(T0.plus(HOUR));

        // Without a minimum of its own the pair needs 10 USD.
        minNotional = null;
        fire(logic, T0.plus(HOUR));
        assertThat(buys()).containsExactly(T0.plus(HOUR));

        tradable = false;
        fire(logic, T0.plus(HOUR.multipliedBy(2)));
        assertThat(buys()).hasSize(1);
        assertThat(logic.nextWakeUp()).isEqualTo(T0.plus(HOUR.multipliedBy(3)));
    }

    @Test
    void unreadablePairRulesAreTriedAgainWithoutLosingTheBuy() {
        DcaLogic logic = logic("1h", T0, null);
        redisDown = true;
        fire(logic, T0.plusSeconds(1));
        assertThat(emitted).isEmpty();
        assertThat(logic.nextWakeUp()).isEqualTo(T0.plusSeconds(1).plus(DcaLogic.RETRY));

        // Not before the retry time; the retry survives a restart.
        fire(logic, T0.plusSeconds(30));
        DcaLogic restarted = logic("1h", T0, logic.state());
        redisDown = false;
        fire(restarted, T0.plusSeconds(61));

        assertThat(buys()).containsExactly(T0);
        assertThat(restarted.nextWakeUp()).isEqualTo(T0.plus(HOUR));
    }

    @Test
    void retriesAcrossTheNextDueTimeStillBuyOnce() {
        DcaLogic logic = logic("1h", T0, null);
        fire(logic, T0);
        redisDown = true;
        fire(logic, T0.plus(HOUR).plusSeconds(1));
        Instant retry = logic.nextWakeUp();
        redisDown = false;
        // Redis comes back only after the next due time too.
        fire(logic, T0.plus(HOUR.multipliedBy(2)).plusSeconds(5));
        assertThat(retry).isBefore(T0.plus(HOUR.multipliedBy(2)));

        assertThat(buys()).containsExactly(T0, T0.plus(HOUR.multipliedBy(2)));
    }
}
