package com.cryptotrading.common.leader;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class LeaderOnlyTest {

    final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(CommonLeaderAutoConfiguration.class))
            .withPropertyValues("spring.application.name=market-data")
            .withBean(Jobs.class)
            .withBean(LeaderOnlyJobs.class);

    // Static: the beans are class proxies, whose own instance fields stay empty.
    static final AtomicInteger RUNS = new AtomicInteger();
    static final AtomicInteger ALWAYS = new AtomicInteger();
    static final AtomicInteger CLASS_LEVEL_RUNS = new AtomicInteger();

    static class Jobs {

        @LeaderOnly
        public void leaderWork() {
            RUNS.incrementAndGet();
        }

        public void everywhere() {
            ALWAYS.incrementAndGet();
        }

        @LeaderOnly
        public int withResult() {
            return 1;
        }
    }

    @LeaderOnly
    static class LeaderOnlyJobs {

        public void work() {
            CLASS_LEVEL_RUNS.incrementAndGet();
        }
    }

    @Test
    void methodsRunOnlyOnTheLeader() {
        RUNS.set(0);
        ALWAYS.set(0);
        CLASS_LEVEL_RUNS.set(0);
        runner.run(context -> {
            Jobs jobs = context.getBean(Jobs.class);
            LeaderOnlyJobs classLevel = context.getBean(LeaderOnlyJobs.class);
            LeaderState state = context.getBean(LeaderState.class);
            assertThat(state.role()).isEqualTo("market-data");

            jobs.leaderWork();
            jobs.everywhere();
            classLevel.work();
            assertThat(RUNS).hasValue(0);
            assertThat(ALWAYS).hasValue(1);
            assertThat(CLASS_LEVEL_RUNS).hasValue(0);

            state.grant(1);
            jobs.leaderWork();
            classLevel.work();
            assertThat(RUNS).hasValue(1);
            assertThat(CLASS_LEVEL_RUNS).hasValue(1);
            assertThat(jobs.withResult()).isEqualTo(1);

            state.revoke();
            jobs.leaderWork();
            assertThat(RUNS).hasValue(1);
            assertThatThrownBy(jobs::withResult).hasMessageContaining("void methods only");
        });
    }

    @Test
    void withoutDataSourceThereIsNoElectionButTheStateExists() {
        runner.run(
                context -> assertThat(context).hasSingleBean(LeaderState.class).doesNotHaveBean(LeaderElection.class));
    }

    @Test
    void roleCanBeSet() {
        runner.withPropertyValues("crypto-trading.leader.role=order-trade-updates")
                .run(context ->
                        assertThat(context.getBean(LeaderState.class).role()).isEqualTo("order-trade-updates"));
    }
}
