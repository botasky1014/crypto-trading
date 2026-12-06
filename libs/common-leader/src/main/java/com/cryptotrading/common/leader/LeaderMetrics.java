package com.cryptotrading.common.leader;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.MeterBinder;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.springframework.context.event.EventListener;

/**
 * Leader metrics (design.md 9.3), tag {@code role}:
 *
 * <ul>
 *   <li>{@code leader_change_total}: times this instance became leader; summed over the instances it is the
 *       number of leader changes;
 *   <li>{@code leader_active}: 1 while this instance is leader, else 0 (with the common {@code instance} tag:
 *       which instance leads);
 *   <li>{@code leader_epoch}: epoch of this instance's current term, 0 when not leader.
 * </ul>
 */
class LeaderMetrics implements MeterBinder {

    private final LeaderState state;
    private final List<Counter> changes = new CopyOnWriteArrayList<>();

    LeaderMetrics(LeaderState state) {
        this.state = state;
    }

    /** Called by Spring Boot for every meter registry. */
    @Override
    public void bindTo(MeterRegistry registry) {
        changes.add(Counter.builder("leader.change")
                .description("Times this instance became leader")
                .tag("role", state.role())
                .register(registry));
        Gauge.builder("leader.active", state, current -> current.isLeader() ? 1 : 0)
                .description("1 while this instance is leader")
                .tag("role", state.role())
                .register(registry);
        Gauge.builder("leader.epoch", state, current -> current.epoch().orElse(0))
                .description("Fencing epoch of this instance's current term, 0 when not leader")
                .tag("role", state.role())
                .register(registry);
    }

    @EventListener
    void onGranted(LeaderGrantedEvent event) {
        changes.forEach(Counter::increment);
    }
}
