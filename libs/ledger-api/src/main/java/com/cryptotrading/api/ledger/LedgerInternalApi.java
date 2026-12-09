package com.cryptotrading.api.ledger;

import java.util.List;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.service.annotation.DeleteExchange;
import org.springframework.web.service.annotation.GetExchange;
import org.springframework.web.service.annotation.HttpExchange;
import org.springframework.web.service.annotation.PostExchange;

/**
 * ledger's internal API (design.md 7.2): only service clients with scope {@code internal.ledger}; never through the
 * gateway. Create a client with {@code internalHttpClients.create(LedgerInternalApi.class, LedgerInternalApi.SERVICE)}.
 * Errors are Problem Details with ledger's codes (e.g. 409 INSUFFICIENT_BALANCE), thrown as RestClient exceptions.
 */
@HttpExchange("/internal")
public interface LedgerInternalApi {

    /** {@code spring.application.name} of ledger: the service id for discovery. */
    String SERVICE = "ledger";

    /**
     * Opens the user's account (design.md 5.1.1): balance rows and the opening USD. Idempotent; always 200 with the
     * funding status, also when PLATFORM is short of USD.
     */
    @PostExchange("/accounts/{userId}/provision")
    ProvisionResponse provision(@PathVariable String userId);

    /** The user's balances, sorted by asset; empty when the account was never opened. */
    @GetExchange("/accounts/{userId}/balances")
    List<BalanceResponse> balances(@PathVariable String userId);

    /**
     * Resets the account (design.md 5.1.2, P6-T07) once the reset sold what it could: every non-USD balance left goes
     * to PLATFORM (DUST), all USD back to PLATFORM (RECLAIM), then the opening USD is allocated again. Idempotent per
     * reset id. 409 RESET_NOT_READY while anything of the user is frozen (orders not settled yet), 404
     * ACCOUNT_NOT_FOUND for an account that was never opened.
     */
    @PostExchange("/accounts/{userId}/reset")
    ResetAccountResponse reset(@PathVariable String userId, @RequestBody ResetAccountRequest request);

    /**
     * The user's portfolio summary for risk R06 / R07 (P7-T02), computed from the read model at the last prices; also
     * refreshes the Redis cache {@code pf:summary:{userId}}. Always 200 (zeros for a user without holdings).
     */
    @GetExchange("/portfolio/{userId}/summary")
    PortfolioSummaryResponse portfolioSummary(@PathVariable String userId);

    /** Freezes for an order (design.md 5.3.2): 201 created, 200 the same freeze existed; 409 on shortage / conflict. */
    @PostExchange("/freezes")
    FreezeResponse freeze(@RequestBody FreezeRequest request);

    /** Releases what is still frozen for the order; idempotent (204), 404 when the order has no freeze. */
    @DeleteExchange("/freezes/{orderId}")
    void release(@PathVariable long orderId);
}
