package com.cryptotrading.strategy.client;

import com.cryptotrading.api.order.OrderInternalApi;
import com.cryptotrading.api.order.SystemOrderRequest;
import com.cryptotrading.api.order.SystemOrderResponse;
import com.cryptotrading.common.web.client.InternalHttpClients;
import org.springframework.stereotype.Component;

/**
 * order's internal order API with strategy's service client token (svc-strategy, internal.order; P7-T09). The same
 * idempotency key always gets the same order. Throws what the call throws (RestClientException and its 4xx / 5xx
 * subclasses, no order instance, no token).
 */
@Component
public class OrderPlacementClient {

    private final OrderInternalApi orders;

    public OrderPlacementClient(InternalHttpClients clients) {
        this.orders = clients.create(OrderInternalApi.class, OrderInternalApi.SERVICE);
    }

    public SystemOrderResponse place(SystemOrderRequest request) {
        return orders.place(request);
    }

    /** Requests the cancel of the user's order; the order as it is now (P7-T08). */
    public SystemOrderResponse cancel(String userId, long orderId) {
        return orders.cancel(userId, orderId);
    }
}
