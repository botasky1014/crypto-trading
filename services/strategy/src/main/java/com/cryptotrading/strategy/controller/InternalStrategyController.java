package com.cryptotrading.strategy.controller;

import com.cryptotrading.api.strategy.PauseAllResponse;
import com.cryptotrading.common.audit.AuditContext;
import com.cryptotrading.strategy.service.StrategyService;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Internal API for account's reset (design.md 5.1.2, 7.2, P7-T09; contract libs/strategy-api): service clients with
 * scope {@code internal.strategy} only (common-web); the gateway never routes {@code /internal}. Audited as the system
 * actor {@value #RESET_ACTOR} on behalf of the user.
 */
@RestController
@RequestMapping("/internal")
public class InternalStrategyController {

    static final String RESET_ACTOR = AuditContext.SYSTEM_PREFIX + "account-reset";

    private final StrategyService strategies;

    public InternalStrategyController(StrategyService strategies) {
        this.strategies = strategies;
    }

    @PostMapping("/users/{userId}/pause-all")
    public PauseAllResponse pauseAll(@PathVariable String userId) {
        return AuditContext.callAsSystem(
                RESET_ACTOR,
                () -> AuditContext.callOnBehalfOf(userId, () -> new PauseAllResponse(strategies.pauseAll(userId))));
    }
}
