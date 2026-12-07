package com.cryptotrading.order.service;

import com.cryptotrading.order.model.dto.OrderResponse;
import com.cryptotrading.order.model.dto.PlaceOrderRequest;
import com.cryptotrading.order.model.enums.OrderSource;
import java.util.UUID;

/** Order placement (design.md 5.3.2). */
public interface OrderService {

    /**
     * Places an order: idempotency, trading guard, R08, risk, freeze; ends in FUNDS_FROZEN (queued for submission)
     * or REJECTED_LOCAL. A repeated {@code idempotencyKey} of the same user returns the first request's order as it
     * is now, without doing anything else.
     *
     * @throws com.cryptotrading.common.core.error.BusinessException INVALID_ORDER when the request is not a valid
     *     market or limit order
     */
    OrderResponse place(String userId, UUID idempotencyKey, PlaceOrderRequest request, OrderSource source);
}
