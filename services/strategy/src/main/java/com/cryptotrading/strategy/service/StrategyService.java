package com.cryptotrading.strategy.service;

import com.cryptotrading.common.web.paging.PageResponse;
import com.cryptotrading.strategy.model.dto.CreateStrategyRequest;
import com.cryptotrading.strategy.model.dto.SignalView;
import com.cryptotrading.strategy.model.dto.StrategyTypeView;
import com.cryptotrading.strategy.model.dto.StrategyView;
import com.cryptotrading.strategy.model.dto.UpdateStrategyRequest;
import java.util.List;

/**
 * Strategy definitions and the users' instances (design.md 5.7.2, P7-T04). Every instance method takes the
 * signed-in user: other users' and deleted instances are {@code STRATEGY_NOT_FOUND}.
 */
public interface StrategyService {

    /** The built-in types with their parameter schemas. */
    List<StrategyTypeView> types();

    /** The user's instances, oldest first. */
    List<StrategyView> list(String userId);

    StrategyView get(String userId, long id);

    /** Creates a PAUSED instance after checking the pair and the parameters (audited STRATEGY_CREATE). */
    StrategyView create(String userId, CreateStrategyRequest request);

    /** New pair and parameters of a PAUSED instance (audited STRATEGY_UPDATE); 409 STRATEGY_RUNNING otherwise. */
    StrategyView update(String userId, long id, UpdateStrategyRequest request);

    /** Deletes a PAUSED instance, keeping its row and signals (audited STRATEGY_DELETE). */
    void delete(String userId, long id);

    /** Starts the instance (audited STRATEGY_START); 409 STRATEGY_LIMIT_REACHED beyond the running limit. */
    StrategyView start(String userId, long id);

    /** Pauses the instance (audited STRATEGY_PAUSE). */
    StrategyView pause(String userId, long id);

    /**
     * Pauses every running instance of the user (account reset, P7-T09), each audited STRATEGY_PAUSE.
     *
     * @return how many were running
     */
    int pauseAll(String userId);

    /** The instance's signals, newest first. */
    PageResponse<SignalView> signals(String userId, long id, int page, int size);
}
