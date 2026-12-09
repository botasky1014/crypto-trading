package com.cryptotrading.api.strategy;

import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.service.annotation.HttpExchange;
import org.springframework.web.service.annotation.PostExchange;

/**
 * strategy's internal API (design.md 7.2): only service clients with scope {@code internal.strategy}; never through
 * the gateway. Create a client with {@code internalHttpClients.create(StrategyInternalApi.class,
 * StrategyInternalApi.SERVICE)}.
 */
@HttpExchange("/internal")
public interface StrategyInternalApi {

    /** {@code spring.application.name} of strategy: the service id for discovery. */
    String SERVICE = "strategy";

    /**
     * Pauses every running strategy instance of the user (an account reset, design.md 5.1.2); idempotent. Each pause
     * is audited as {@code STRATEGY_PAUSE} by {@code system:account-reset} on behalf of the user.
     */
    @PostExchange("/users/{userId}/pause-all")
    PauseAllResponse pauseAll(@PathVariable String userId);
}
