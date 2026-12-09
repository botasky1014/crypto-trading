package com.cryptotrading.strategy.scheduler;

import com.cryptotrading.strategy.model.dto.BarData;
import com.cryptotrading.strategy.model.dto.OrderUpdate;
import com.cryptotrading.strategy.model.enums.BarTimeframe;
import com.cryptotrading.strategy.strategy.StrategyLogic;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * A logic that records what it saw: "start=close" per bar (a bar with the same start replaces the entry), the order
 * ids and timer calls. Its state is that list as a JSON array.
 */
final class RecordingLogic implements StrategyLogic {

    static final JsonMapper JSON = JsonMapper.builder().build();

    final List<String> seen = new ArrayList<>();
    final int warmup;

    @Nullable
    Instant wakeUp;

    RecordingLogic(@Nullable String state, int warmup, @Nullable Instant wakeUp) {
        if (state != null) {
            seen.addAll(JSON.readValue(state, new TypeReference<List<String>>() {}));
        }
        this.warmup = warmup;
        this.wakeUp = wakeUp;
    }

    static List<String> parse(String state) {
        return JSON.readValue(state, new TypeReference<List<String>>() {});
    }

    @Override
    public BarTimeframe timeframe() {
        return BarTimeframe.M5;
    }

    @Override
    public int warmupBars() {
        return warmup;
    }

    @Override
    public void onBar(BarData bar) {
        String prefix = bar.start() + "=";
        if (!seen.isEmpty() && seen.getLast().startsWith(prefix)) {
            seen.removeLast();
        }
        seen.add(prefix + bar.close().toPlainString());
    }

    @Override
    public void onOrder(OrderUpdate update) {
        seen.add("order=" + update.orderId());
    }

    @Override
    public @Nullable Instant nextWakeUp() {
        return wakeUp;
    }

    @Override
    public void onTimer(Instant now) {
        seen.add("timer");
        wakeUp = null;
    }

    @Override
    public String state() {
        return JSON.writeValueAsString(seen);
    }
}
