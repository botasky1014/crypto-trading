package com.cryptotrading.strategy.client;

import com.cryptotrading.api.ledger.BalanceResponse;
import com.cryptotrading.api.ledger.LedgerInternalApi;
import com.cryptotrading.common.web.client.InternalHttpClients;
import java.math.BigDecimal;
import org.springframework.stereotype.Component;

/**
 * ledger's balances with strategy's service client token (svc-strategy, internal.ledger; P7-T09): a sell of a
 * strategy's whole position is capped at what the user really has. Throws what the call throws.
 */
@Component
public class LedgerBalancesClient {

    private final LedgerInternalApi ledger;

    public LedgerBalancesClient(InternalHttpClients clients) {
        this.ledger = clients.create(LedgerInternalApi.class, LedgerInternalApi.SERVICE);
    }

    /** The user's available balance of the asset; 0 without one. */
    public BigDecimal available(String userId, String asset) {
        return ledger.balances(userId).stream()
                .filter(balance -> balance.asset().equals(asset))
                .map(BalanceResponse::available)
                .findFirst()
                .orElse(BigDecimal.ZERO);
    }
}
