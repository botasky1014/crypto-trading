package com.cryptotrading.account.client;

import com.cryptotrading.api.ledger.LedgerInternalApi;
import com.cryptotrading.api.ledger.ProvisionResponse;
import com.cryptotrading.common.web.client.InternalHttpClients;
import org.springframework.stereotype.Component;

/** ledger's internal API (design.md 7.2) with account's service client token (svc-account, scope internal.ledger). */
@Component
public class LedgerClient {

    private final LedgerInternalApi ledger;

    public LedgerClient(InternalHttpClients clients) {
        this.ledger = clients.create(LedgerInternalApi.class, LedgerInternalApi.SERVICE);
    }

    /**
     * Opens the user's account in ledger; idempotent.
     *
     * @throws org.springframework.web.client.RestClientException when ledger cannot be reached or fails
     */
    public ProvisionResponse provision(String userId) {
        return ledger.provision(userId);
    }
}
