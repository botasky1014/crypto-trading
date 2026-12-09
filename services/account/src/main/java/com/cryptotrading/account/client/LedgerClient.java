package com.cryptotrading.account.client;

import com.cryptotrading.api.ledger.BalanceResponse;
import com.cryptotrading.api.ledger.LedgerInternalApi;
import com.cryptotrading.api.ledger.ProvisionResponse;
import com.cryptotrading.api.ledger.ResetAccountRequest;
import com.cryptotrading.api.ledger.ResetAccountResponse;
import com.cryptotrading.common.web.client.InternalHttpClients;
import java.util.List;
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

    /**
     * The user's balances, sorted by asset (P6-T07).
     *
     * @throws org.springframework.web.client.RestClientException when ledger cannot be reached or fails
     */
    public List<BalanceResponse> balances(String userId) {
        return ledger.balances(userId);
    }

    /**
     * The ledger part of the reset (P6-T07); idempotent per reset id.
     *
     * @throws org.springframework.web.client.HttpClientErrorException.Conflict RESET_NOT_READY while anything of the
     *     user is frozen
     * @throws org.springframework.web.client.RestClientException when ledger cannot be reached or fails
     */
    public ResetAccountResponse reset(String userId, long resetId) {
        return ledger.reset(userId, new ResetAccountRequest(Long.toString(resetId)));
    }
}
