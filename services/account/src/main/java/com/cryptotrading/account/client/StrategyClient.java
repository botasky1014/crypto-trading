package com.cryptotrading.account.client;

import com.cryptotrading.common.web.client.InternalHttpClients;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.cloud.client.discovery.DiscoveryClient;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * strategy's internal API for the reset (design.md 5.1.2 step 5). strategy is not deployed before P7: while no
 * instance is registered (and no fixed address is configured) the step is skipped and recorded as such (P6-T07;
 * P7-T09 removes the skip).
 */
@Component
public class StrategyClient {

    private final InternalHttpClients clients;
    private final ObjectProvider<DiscoveryClient> discovery;
    private final Environment environment;

    public StrategyClient(
            InternalHttpClients clients, ObjectProvider<DiscoveryClient> discovery, Environment environment) {
        this.clients = clients;
        this.discovery = discovery;
        this.environment = environment;
    }

    /**
     * Pauses the user's strategies.
     *
     * @return false when strategy is not deployed (nothing was called)
     * @throws org.springframework.web.client.RestClientException when strategy is deployed but fails
     */
    public boolean pauseAll(String userId) {
        if (!deployed()) {
            return false;
        }
        clients.create(StrategyInternalApi.class, StrategyInternalApi.SERVICE).pauseAll(userId);
        return true;
    }

    private boolean deployed() {
        if (environment.containsProperty("crypto-trading.internal-client.urls." + StrategyInternalApi.SERVICE)) {
            return true;
        }
        DiscoveryClient client = discovery.getIfAvailable();
        return client != null
                && !client.getInstances(StrategyInternalApi.SERVICE).isEmpty();
    }
}
