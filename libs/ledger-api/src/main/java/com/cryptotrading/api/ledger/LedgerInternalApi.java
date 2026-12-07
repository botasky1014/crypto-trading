package com.cryptotrading.api.ledger;

import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.service.annotation.DeleteExchange;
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

    /** Freezes for an order (design.md 5.3.2): 201 created, 200 the same freeze existed; 409 on shortage / conflict. */
    @PostExchange("/freezes")
    FreezeResponse freeze(@RequestBody FreezeRequest request);

    /** Releases what is still frozen for the order; idempotent (204), 404 when the order has no freeze. */
    @DeleteExchange("/freezes/{orderId}")
    void release(@PathVariable long orderId);
}
