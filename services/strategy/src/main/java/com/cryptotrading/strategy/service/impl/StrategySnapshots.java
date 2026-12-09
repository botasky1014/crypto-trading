package com.cryptotrading.strategy.service.impl;

import com.cryptotrading.common.audit.AuditSnapshotProvider;
import com.cryptotrading.strategy.mapper.StrategyInstanceMapper;
import com.cryptotrading.strategy.model.dto.StrategySnapshot;
import com.cryptotrading.strategy.model.entity.StrategyInstance;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

/** Before / after snapshots of {@code STRATEGY} audit records (STRATEGY_*). */
@Component
public class StrategySnapshots implements AuditSnapshotProvider {

    /** Resource type of a strategy instance; resource id = instance id. */
    public static final String STRATEGY = "STRATEGY";

    private final StrategyInstanceMapper instances;

    public StrategySnapshots(StrategyInstanceMapper instances) {
        this.instances = instances;
    }

    @Override
    public String resourceType() {
        return STRATEGY;
    }

    @Override
    public @Nullable Object snapshot(String resourceId) {
        StrategyInstance instance = instances.selectById(Long.parseLong(resourceId));
        if (instance == null) {
            return null;
        }
        return new StrategySnapshot(
                Objects.requireNonNull(instance.getId()),
                Objects.requireNonNull(instance.getUserId()),
                Objects.requireNonNull(instance.getType()),
                Objects.requireNonNull(instance.getSymbol()),
                StrategyJson.object(Objects.requireNonNull(instance.getParams())),
                instance.getStatus(),
                instance.getNextRunAt());
    }
}
