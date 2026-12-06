package com.cryptotrading.common.leader;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

/** {@code @LeaderOnly} on a {@code @Scheduled} method: the scheduler must call through the proxy. */
class LeaderOnlyScheduledTest {

    static final AtomicInteger RUNS = new AtomicInteger();

    @Configuration(proxyBeanMethods = false)
    @EnableScheduling
    static class SchedulingOn {}

    static class Job {
        @Scheduled(fixedDelay = 20)
        @LeaderOnly
        public void tick() {
            RUNS.incrementAndGet();
        }
    }

    @Test
    void scheduledLeaderOnlyMethodRunsOnlyWhileLeader() throws InterruptedException {
        RUNS.set(0);
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(CommonLeaderAutoConfiguration.class))
                .withUserConfiguration(SchedulingOn.class)
                .withPropertyValues("spring.application.name=jobs")
                .withBean(Job.class)
                .run(context -> {
                    Thread.sleep(300);
                    assertThat(RUNS).hasValue(0);

                    context.getBean(LeaderState.class).grant(1);
                    await().atMost(Duration.ofSeconds(5)).until(() -> RUNS.get() > 2);

                    context.getBean(LeaderState.class).revoke();
                    Thread.sleep(100);
                    int afterRevoke = RUNS.get();
                    Thread.sleep(300);
                    assertThat(RUNS.get()).isLessThanOrEqualTo(afterRevoke + 1);
                });
    }
}
