package com.cryptotrading.api.order;

import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.service.annotation.HttpExchange;
import org.springframework.web.service.annotation.PostExchange;

/**
 * order's internal API (design.md 7.2): only service clients with scope {@code internal.order}; never through the
 * gateway. Create a client with {@code internalHttpClients.create(OrderInternalApi.class, OrderInternalApi.SERVICE)}.
 * Errors are Problem Details with order's codes, thrown as RestClient exceptions.
 */
@HttpExchange("/internal")
public interface OrderInternalApi {

    /** {@code spring.application.name} of order: the service id for discovery. */
    String SERVICE = "order";

    /**
     * Places a system order (design.md 5.1.2: the market sells of an account reset, source RESET). Same flow and
     * answer as {@code POST /api/orders}: always 202 with the order as it is now; a repeated idempotency key of the
     * user returns the first order's current status (callers poll that way).
     */
    @PostExchange("/orders")
    SystemOrderResponse place(@Valid @RequestBody SystemOrderRequest request);

    /**
     * Requests the cancel of every open order of the user (design.md 5.1.2) and tells how many are not final yet;
     * repeat until 0. Orders not accepted by Alpaca yet are cancelled by a later call once they are.
     */
    @PostExchange("/users/{userId}/cancel-all")
    CancelAllResponse cancelAll(@PathVariable String userId);
}
