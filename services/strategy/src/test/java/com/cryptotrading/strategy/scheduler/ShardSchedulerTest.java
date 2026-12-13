package com.cryptotrading.strategy.scheduler;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.cryptotrading.common.observability.metrics.StrategyMetrics;
import com.cryptotrading.common.observability.tracing.TraceContinuation;
import com.cryptotrading.strategy.client.MarketDataBarsClient;
import com.cryptotrading.strategy.client.MemberLeases;
import com.cryptotrading.strategy.client.PairRulesClient;
import com.cryptotrading.strategy.client.RuntimeStateStore;
import com.cryptotrading.strategy.config.StrategyProperties;
import com.cryptotrading.strategy.model.dto.RunningInstance;
import com.cryptotrading.strategy.model.enums.StrategyType;
import com.cryptotrading.strategy.service.SignalService;
import com.cryptotrading.strategy.service.StrategyRuntimeService;
import com.cryptotrading.strategy.strategy.StrategyLogics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

/** The orderly shutdown against a rebalance on the scheduler's thread (CI failure of ShardingIntegrationTest). */
class ShardSchedulerTest {

    static final RunningInstance INSTANCE =
            new RunningInstance(7, "u-1", StrategyType.MA_CROSS, "BTC/USD", "{}", 3, Instant.EPOCH);

    final MemberLeases leases = mock(MemberLeases.class);
    final StrategyRuntimeService runtime = mock(StrategyRuntimeService.class);
    final Runners runners = new Runners();
    final ShardScheduler scheduler = new ShardScheduler(
            leases,
            runtime,
            runners,
            new StrategyLogics(List.of()),
            mock(RuntimeStateStore.class),
            mock(MarketDataBarsClient.class),
            mock(SignalService.class),
            mock(PairRulesClient.class),
            new StrategyProperties(),
            Clock.systemUTC(),
            new StrategyMetrics(new SimpleMeterRegistry()),
            TraceContinuation.NONE);

    ShardSchedulerTest() {
        given(leases.self()).willReturn("me");
        given(leases.members()).willReturn(Set.of("me"));
    }

    @Test
    void aShutdownWaitsForTheRebalanceInFlightAndStopsWhatItStarted() throws InterruptedException {
        CountDownLatch inRebalance = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        given(runtime.running()).willAnswer(call -> {
            inRebalance.countDown();
            assertThat(release.await(10, TimeUnit.SECONDS)).isTrue();
            return List.of(INSTANCE);
        });

        Thread rebalance = Thread.ofPlatform().start(scheduler::rebalance);
        assertThat(inRebalance.await(10, TimeUnit.SECONDS)).isTrue();
        Thread shutdown = Thread.ofPlatform().start(() -> {
            try {
                scheduler.shutdown();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        // The shutdown waits for the rebalance instead of running beside it.
        await().atMost(Duration.ofSeconds(5)).until(() -> shutdown.getState() == Thread.State.BLOCKED);

        release.countDown();
        rebalance.join(Duration.ofSeconds(10));
        shutdown.join(Duration.ofSeconds(10));

        // The runner the rebalance started is stopped by the shutdown that came after it, then the lease is given up.
        assertThat(runners.ids()).isEmpty();
        InOrder order = inOrder(runtime, leases);
        order.verify(runtime).running();
        order.verify(leases).leave();
    }

    @Test
    void noRebalanceAfterTheShutdown() throws InterruptedException {
        given(runtime.running()).willReturn(List.of(INSTANCE));
        scheduler.rebalance();
        assertThat(runners.ids()).containsExactly(7L);

        scheduler.shutdown();
        scheduler.rebalance();

        assertThat(runners.ids()).isEmpty();
        verify(leases, times(1)).renew();
        verify(runtime, times(1)).running();
    }
}
