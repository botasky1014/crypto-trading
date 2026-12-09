package com.cryptotrading.account.client;

import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.service.annotation.HttpExchange;
import org.springframework.web.service.annotation.PostExchange;

/**
 * strategy's internal API as far as the reset needs it (design.md 7.2). strategy comes in P7; this interface then
 * moves to its contract library (libs/strategy-api, P7-T09).
 */
@HttpExchange("/internal")
public interface StrategyInternalApi {

    String SERVICE = "strategy";

    /** Pauses every running strategy of the user; idempotent. */
    @PostExchange("/users/{userId}/pause-all")
    void pauseAll(@PathVariable String userId);
}
