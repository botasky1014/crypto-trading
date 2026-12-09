package com.cryptotrading.account.client;

import com.cryptotrading.api.order.CancelAllResponse;
import com.cryptotrading.api.order.OrderInternalApi;
import com.cryptotrading.api.order.SystemOrderRequest;
import com.cryptotrading.api.order.SystemOrderResponse;
import com.cryptotrading.common.web.client.InternalHttpClients;
import java.math.BigDecimal;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** order's internal API (design.md 7.2) with account's service client token (svc-account, scope internal.order). */
@Component
public class OrderClient {

    private final OrderInternalApi order;

    public OrderClient(InternalHttpClients clients) {
        this.order = clients.create(OrderInternalApi.class, OrderInternalApi.SERVICE);
    }

    /**
     * Requests the cancel of every open order of the user.
     *
     * @throws org.springframework.web.client.RestClientException when order cannot be reached or fails
     */
    public CancelAllResponse cancelAll(String userId) {
        return order.cancelAll(userId);
    }

    /**
     * A market sell of a reset (source RESET, IOC); repeating it with the same key returns the order as it is now.
     *
     * @throws org.springframework.web.client.RestClientException when order cannot be reached or fails
     */
    public SystemOrderResponse resetSell(String userId, UUID idempotencyKey, String symbol, BigDecimal qty) {
        return order.place(new SystemOrderRequest(
                userId, idempotencyKey, "RESET", symbol, "SELL", "MARKET", "IOC", qty, null, null));
    }
}
