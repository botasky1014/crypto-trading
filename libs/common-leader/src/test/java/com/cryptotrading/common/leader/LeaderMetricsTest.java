package com.cryptotrading.common.leader;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

class LeaderMetricsTest {

    @Test
    void countsElectionsAndShowsTheCurrentTerm() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        LeaderState state = new LeaderState("market-data");
        LeaderMetrics metrics = new LeaderMetrics(state);
        metrics.bindTo(registry);

        assertThat(registry.get("leader.active")
                        .tag("role", "market-data")
                        .gauge()
                        .value())
                .isZero();
        assertThat(registry.get("leader.epoch").gauge().value()).isZero();

        state.grant(4);
        metrics.onGranted(new LeaderGrantedEvent("market-data", 4));

        assertThat(registry.get("leader.change")
                        .tag("role", "market-data")
                        .counter()
                        .count())
                .isEqualTo(1);
        assertThat(registry.get("leader.active").gauge().value()).isEqualTo(1);
        assertThat(registry.get("leader.epoch").gauge().value()).isEqualTo(4);
    }
}
