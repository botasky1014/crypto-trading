package com.cryptotrading.strategy.service.impl;

import com.cryptotrading.common.audit.Audited;
import com.cryptotrading.common.core.error.BusinessException;
import com.cryptotrading.strategy.config.StrategyProperties;
import com.cryptotrading.strategy.exception.StrategyErrorCode;
import com.cryptotrading.strategy.mapper.StrategyInstanceMapper;
import com.cryptotrading.strategy.model.entity.StrategyInstance;
import com.cryptotrading.strategy.model.enums.StrategyStatus;
import com.cryptotrading.strategy.model.enums.StrategyType;
import java.time.Clock;
import java.util.List;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * The audited changes of instances, each in its own transaction (a separate bean, so the audit aspect sees the
 * calls). Callers have already checked that the instance belongs to the user, so a failure record never carries
 * another user's snapshot; the rows are locked and checked again here.
 */
@Component
public class StrategyRecords {

    private final StrategyInstanceMapper instances;
    private final StrategyProperties properties;
    private final Clock clock;

    public StrategyRecords(StrategyInstanceMapper instances, StrategyProperties properties, Clock clock) {
        this.instances = instances;
        this.properties = properties;
        this.clock = clock;
    }

    @Transactional
    @Audited(action = "STRATEGY_CREATE", resourceType = StrategySnapshots.STRATEGY, resourceId = "#result?.id")
    public StrategyInstance create(String userId, StrategyType type, String symbol, String params) {
        StrategyInstance instance = new StrategyInstance();
        instance.setUserId(userId);
        instance.setType(type);
        instance.setSymbol(symbol);
        instance.setParams(params);
        instance.setStatus(StrategyStatus.PAUSED);
        instances.insert(instance);
        return instance;
    }

    @Transactional
    @Audited(action = "STRATEGY_UPDATE", resourceType = StrategySnapshots.STRATEGY, resourceId = "#id")
    public StrategyInstance update(String userId, long id, String symbol, String params) {
        StrategyInstance instance = locked(userId, id);
        requirePaused(instance);
        instance.setSymbol(symbol);
        instance.setParams(params);
        instances.updateById(instance);
        return instance;
    }

    @Transactional
    @Audited(action = "STRATEGY_DELETE", resourceType = StrategySnapshots.STRATEGY, resourceId = "#id")
    public StrategyInstance delete(String userId, long id) {
        StrategyInstance instance = locked(userId, id);
        requirePaused(instance);
        instance.setStatus(StrategyStatus.DELETED);
        instance.setDeletedAt(clock.instant());
        instance.setNextRunAt(null);
        instances.updateById(instance);
        return instance;
    }

    /**
     * Starts the instance; already running is not an error. All instances of the user are locked first, so two
     * starts of the same user cannot both pass the running limit.
     */
    @Transactional
    @Audited(action = "STRATEGY_START", resourceType = StrategySnapshots.STRATEGY, resourceId = "#id")
    public StrategyInstance start(String userId, long id) {
        List<String> statuses = instances.lockStatusesOfUser(userId);
        StrategyInstance instance = locked(userId, id);
        if (instance.getStatus() == StrategyStatus.RUNNING) {
            return instance;
        }
        long running =
                statuses.stream().filter(StrategyStatus.RUNNING.name()::equals).count();
        int limit = properties.getMaxRunningPerUser();
        if (running >= limit) {
            throw new BusinessException(
                            StrategyErrorCode.STRATEGY_LIMIT_REACHED,
                            "At most " + limit + " strategy instances can run at the same time")
                    .withProperty("limit", limit);
        }
        instance.setStatus(StrategyStatus.RUNNING);
        instance.setStartedAt(clock.instant());
        instances.updateById(instance);
        return instance;
    }

    /** Pauses the instance; already paused is not an error. */
    @Transactional
    @Audited(action = "STRATEGY_PAUSE", resourceType = StrategySnapshots.STRATEGY, resourceId = "#id")
    public StrategyInstance pause(String userId, long id) {
        StrategyInstance instance = locked(userId, id);
        if (instance.getStatus() == StrategyStatus.PAUSED) {
            return instance;
        }
        instance.setStatus(StrategyStatus.PAUSED);
        instance.setPausedAt(clock.instant());
        instances.updateById(instance);
        return instance;
    }

    private StrategyInstance locked(String userId, long id) {
        StrategyInstance instance = instances.selectForUpdate(id);
        if (instance == null
                || !userId.equals(instance.getUserId())
                || instance.getStatus() == StrategyStatus.DELETED) {
            throw StrategyServiceImpl.notFound(id);
        }
        return instance;
    }

    private static void requirePaused(StrategyInstance instance) {
        if (instance.getStatus() == StrategyStatus.RUNNING) {
            throw new BusinessException(
                    StrategyErrorCode.STRATEGY_RUNNING, "Pause the strategy before changing or deleting it");
        }
    }
}
