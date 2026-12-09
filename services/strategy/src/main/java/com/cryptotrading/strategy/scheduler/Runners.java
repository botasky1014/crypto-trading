package com.cryptotrading.strategy.scheduler;

import com.cryptotrading.strategy.model.dto.BarData;
import com.cryptotrading.strategy.model.dto.OrderUpdate;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

/**
 * The runners of this service instance, by strategy instance id. The Kafka listener hands every bar and order event
 * to all of them; each runner keeps only its own pair (and user).
 */
@Component
public class Runners {

    private final ConcurrentMap<Long, StrategyRunner> runners = new ConcurrentHashMap<>();

    /** A live bar for the runners of its pair. */
    public void dispatch(BarData bar) {
        runners.values().forEach(runner -> runner.offerBar(bar));
    }

    /** An order event for the runners of its user and pair. */
    public void dispatch(OrderUpdate update) {
        runners.values().forEach(runner -> runner.offerOrder(update));
    }

    /** Ids of the strategy instances running here. */
    public Set<Long> ids() {
        return Set.copyOf(runners.keySet());
    }

    @Nullable
    StrategyRunner get(long id) {
        return runners.get(id);
    }

    void put(StrategyRunner runner) {
        runners.put(runner.instance().id(), runner);
    }

    void remove(long id) {
        runners.remove(id);
    }

    Collection<StrategyRunner> all() {
        return List.copyOf(runners.values());
    }

    int size() {
        return runners.size();
    }
}
