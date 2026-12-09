package com.cryptotrading.account.client;

import com.cryptotrading.api.strategy.StrategyInternalApi;
import com.cryptotrading.common.web.client.InternalHttpClients;
import org.springframework.stereotype.Component;

/**
 * strategy's internal API for the reset (design.md 5.1.2 step 5; contract libs/strategy-api, P7-T09) with account's
 * service client token (svc-account, internal.strategy).
 */
@Component
public class StrategyClient {

    private final StrategyInternalApi strategy;

    public StrategyClient(InternalHttpClients clients) {
        this.strategy = clients.create(StrategyInternalApi.class, StrategyInternalApi.SERVICE);
    }

    /**
     * Pauses the user's running strategies; repeating it changes nothing.
     *
     * @return how many were running
     * @throws org.springframework.web.client.RestClientException when strategy cannot be reached or fails (the step
     *     is tried again)
     */
    public int pauseAll(String userId) {
        return strategy.pauseAll(userId).paused();
    }
}
