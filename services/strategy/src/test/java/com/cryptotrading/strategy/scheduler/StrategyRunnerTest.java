package com.cryptotrading.strategy.scheduler;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.cryptotrading.common.observability.metrics.StrategyMetrics;
import com.cryptotrading.common.observability.tracing.TraceContinuation;
import com.cryptotrading.strategy.client.MarketDataBarsClient;
import com.cryptotrading.strategy.client.PairRulesClient;
import com.cryptotrading.strategy.client.RuntimeStateStore;
import com.cryptotrading.strategy.config.StrategyProperties;
import com.cryptotrading.strategy.model.dto.BarData;
import com.cryptotrading.strategy.model.dto.OrderUpdate;
import com.cryptotrading.strategy.model.dto.RunningInstance;
import com.cryptotrading.strategy.model.dto.RuntimeSnapshot;
import com.cryptotrading.strategy.model.enums.BarTimeframe;
import com.cryptotrading.strategy.model.enums.StrategyType;
import com.cryptotrading.strategy.service.SignalService;
import com.cryptotrading.strategy.strategy.StrategyContext;
import com.cryptotrading.strategy.strategy.StrategyLogic;
import com.cryptotrading.strategy.strategy.StrategyLogicFactory;
import com.cryptotrading.strategy.strategy.StrategyLogics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClientException;

class StrategyRunnerTest {

    static final Instant T1 = Instant.parse("2026-12-09T08:00:00Z");
    static final Instant T2 = T1.plus(Duration.ofMinutes(5));
    static final Instant T3 = T2.plus(Duration.ofMinutes(5));
    static final Instant T4 = T3.plus(Duration.ofMinutes(5));
    static final String USER = "u-1";
    static final RunningInstance INSTANCE =
            new RunningInstance(7, USER, StrategyType.MA_CROSS, "BTC/USD", "{}", 3, Instant.EPOCH);

    final RuntimeStateStore store = mock(RuntimeStateStore.class);
    final MarketDataBarsClient history = mock(MarketDataBarsClient.class);
    final StrategyProperties.RuntimeSettings settings = new StrategyProperties.RuntimeSettings();
    final List<String> saved = new CopyOnWriteArrayList<>();
    final List<@Nullable Instant> savedLastBars = new CopyOnWriteArrayList<>();
    final AtomicBoolean owner = new AtomicBoolean(true);
    final StrategyMetrics metrics = new StrategyMetrics(new SimpleMeterRegistry());

    int warmup;

    @Nullable
    Instant wakeUp;

    @Nullable
    StrategyRunner runner;

    StrategyRunnerTest() {
        settings.setHistoryAttempts(2);
        given(store.save(anyLong(), anyString(), any(), anyString(), any())).willAnswer(call -> {
            if (!owner.get()) {
                return false;
            }
            savedLastBars.add(call.getArgument(2));
            saved.add(call.getArgument(3));
            return true;
        });
    }

    @AfterEach
    void stop() throws InterruptedException {
        if (runner != null) {
            runner.stop();
            runner.awaitStop(Duration.ofSeconds(2));
        }
    }

    static BarData bar(Instant start, String close) {
        BigDecimal price = new BigDecimal(close);
        return new BarData("BTC/USD", BarTimeframe.M5, start, price, price, price, price, BigDecimal.ONE);
    }

    static OrderUpdate order(long id, String user, String symbol) {
        return new OrderUpdate(
                "OrderFilled",
                id,
                "ct-" + id,
                user,
                symbol,
                "BUY",
                "MARKET",
                "STRATEGY",
                "FILLED",
                BigDecimal.ONE,
                BigDecimal.ONE,
                BigDecimal.TEN,
                T1,
                null);
    }

    StrategyRunner runner() {
        StrategyLogicFactory factory = new StrategyLogicFactory() {
            @Override
            public StrategyType type() {
                return StrategyType.MA_CROSS;
            }

            @Override
            public StrategyLogic create(RunningInstance instance, @Nullable String state, StrategyContext context) {
                return new RecordingLogic(state, warmup, wakeUp);
            }
        };
        runner = new StrategyRunner(
                INSTANCE,
                "me",
                new StrategyLogics(List.of(factory)),
                store,
                history,
                mock(SignalService.class),
                mock(PairRulesClient.class),
                settings,
                Clock.systemUTC(),
                metrics,
                TraceContinuation.NONE);
        return runner;
    }

    List<String> lastState() {
        return saved.isEmpty() ? List.of() : RecordingLogic.parse(saved.getLast());
    }

    @Test
    void aTakeoverRestoresTheSnapshotCatchesUpAndThenTakesTheLiveBars() {
        given(store.load(7)).willReturn(new RuntimeSnapshot("old", T2, "[\"" + T1 + "=100\",\"" + T2 + "=101\"]", T2));
        // The bar of the snapshot changed after it was written; T3 is new.
        given(history.since("BTC/USD", BarTimeframe.M5, T2)).willReturn(List.of(bar(T2, "102"), bar(T3, "103")));
        StrategyRunner runner = runner();
        // Live bars that arrive during the catch-up: an old one (skipped), the update of T3 and a new one.
        runner.offerBar(bar(T1, "99"));
        runner.offerBar(bar(T3, "104"));
        runner.offerBar(bar(T4, "105"));
        // Not this pair, not this timeframe.
        runner.offerBar(new BarData(
                "ETH/USD",
                BarTimeframe.M5,
                T4,
                BigDecimal.ONE,
                BigDecimal.ONE,
                BigDecimal.ONE,
                BigDecimal.ONE,
                BigDecimal.ONE));

        runner.start();

        await().atMost(Duration.ofSeconds(5))
                .untilAsserted(() ->
                        assertThat(lastState()).containsExactly(T1 + "=100", T2 + "=102", T3 + "=104", T4 + "=105"));
        verify(store).claim(7, "me");
        assertThat(savedLastBars.getLast()).isEqualTo(T4);
    }

    @Test
    void anInstanceWithoutSnapshotReadsItsWarmUpBars() {
        warmup = 3;
        given(history.latest("BTC/USD", BarTimeframe.M5, 3))
                .willReturn(List.of(bar(T1, "1"), bar(T2, "2"), bar(T3, "3")));

        runner().start();

        await().atMost(Duration.ofSeconds(5))
                .untilAsserted(() -> assertThat(lastState()).containsExactly(T1 + "=1", T2 + "=2", T3 + "=3"));
        verify(history, never()).since(any(), any(), any());
    }

    @Test
    void withoutHistoryItGoesOnWithTheLiveBars() {
        given(store.load(7)).willReturn(new RuntimeSnapshot("old", T1, "[]", T1));
        given(history.since("BTC/USD", BarTimeframe.M5, T1)).willThrow(new RestClientException("market-data down"));
        StrategyRunner runner = runner();
        runner.start();
        runner.offerBar(bar(T2, "7"));

        await().atMost(Duration.ofSeconds(5))
                .untilAsserted(() -> assertThat(lastState()).containsExactly(T2 + "=7"));
    }

    @Test
    void orderEventsOfTheUserAndPairAndDueTimersReachTheLogic() {
        wakeUp = Instant.now().minusSeconds(1);
        StrategyRunner runner = runner();
        runner.start();
        runner.offerOrder(order(1, USER, "ETH/USD"));
        runner.offerOrder(order(2, "someone-else", "BTC/USD"));
        runner.offerOrder(order(3, USER, "BTC/USD"));

        await().atMost(Duration.ofSeconds(5))
                .untilAsserted(() -> assertThat(lastState()).containsExactly("timer", "order=3"));
    }

    @Test
    void aRunnerWhoseSnapshotWasClaimedByAnotherInstanceStops() {
        StrategyRunner runner = runner();
        runner.start();
        await().atMost(Duration.ofSeconds(5)).until(() -> !saved.isEmpty());

        owner.set(false);
        runner.offerBar(bar(T1, "1"));

        await().atMost(Duration.ofSeconds(5)).until(() -> !runner.alive());
    }
}
