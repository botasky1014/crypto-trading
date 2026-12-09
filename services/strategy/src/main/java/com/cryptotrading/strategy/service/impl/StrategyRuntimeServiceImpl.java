package com.cryptotrading.strategy.service.impl;

import com.cryptotrading.strategy.mapper.StrategyInstanceMapper;
import com.cryptotrading.strategy.model.dto.RunningInstance;
import com.cryptotrading.strategy.model.entity.StrategyInstance;
import com.cryptotrading.strategy.service.StrategyRuntimeService;
import java.util.List;
import java.util.Objects;
import org.springframework.stereotype.Service;

@Service
public class StrategyRuntimeServiceImpl implements StrategyRuntimeService {

    private final StrategyInstanceMapper instances;

    public StrategyRuntimeServiceImpl(StrategyInstanceMapper instances) {
        this.instances = instances;
    }

    @Override
    public List<RunningInstance> running() {
        return instances.selectRunning().stream()
                .map(StrategyRuntimeServiceImpl::toRunning)
                .toList();
    }

    private static RunningInstance toRunning(StrategyInstance row) {
        return new RunningInstance(
                Objects.requireNonNull(row.getId()),
                Objects.requireNonNull(row.getUserId()),
                Objects.requireNonNull(row.getType()),
                Objects.requireNonNull(row.getSymbol()),
                Objects.requireNonNull(row.getParams()),
                Objects.requireNonNullElse(row.getVersion(), 0L),
                Objects.requireNonNull(row.getStartedAt(), "started_at of a running instance"));
    }
}
