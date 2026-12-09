package com.cryptotrading.order.service;

import com.cryptotrading.api.order.CancelAllResponse;
import com.cryptotrading.order.model.dto.OrderResponse;
import com.cryptotrading.order.model.entity.Order;

/**
 * Cancelation (design.md 5.3.6, P5-T08): CANCEL_REQUESTED, then Alpaca's cancel; the final status comes from the
 * trade updates (CANCELED, or FILLED when the fills won the race). A cancel Alpaca did not get is sent again by the
 * open orders poll (decided 2026-12-08).
 */
public interface CancelService {

    /**
     * Cancels the user's order. ACCEPTED / PARTIALLY_FILLED → CANCEL_REQUESTED and the call to Alpaca; already
     * CANCEL_REQUESTED → the order as it is (nothing sent).
     *
     * @return the order as it is after the request
     * @throws com.cryptotrading.common.core.error.BusinessException ORDER_NOT_FOUND when it is not the user's,
     *     ORDER_NOT_CANCELABLE in any other status, TOO_MANY_REQUESTS without a token of the user's bucket
     */
    OrderResponse cancel(String userId, long orderId);

    /**
     * Requests the cancel of every ACCEPTED / PARTIALLY_FILLED order of the user (an account reset, design.md 5.1.2,
     * P6-T07), with global ORDER tokens; without a token the open orders poll sends the cancel. Orders not accepted by
     * Alpaca yet are left for a later call.
     *
     * @return how many orders of the user are not final yet, and how many this call moved to CANCEL_REQUESTED
     */
    CancelAllResponse cancelAll(String userId);

    /**
     * The cancel of one order for a system caller (a paused strategy's orders, P7-T08): like {@link #cancel} with the
     * user's bucket, but an order that is final or not cancelable yet (not accepted by Alpaca) is returned as it is
     * instead of refused.
     *
     * @throws com.cryptotrading.common.core.error.BusinessException ORDER_NOT_FOUND when it is not the user's,
     *     TOO_MANY_REQUESTS without a token
     */
    OrderResponse cancelIfOpen(String userId, long orderId);

    /**
     * Sends the cancel of a CANCEL_REQUESTED order again (Alpaca still shows it open), with a global ORDER token.
     *
     * @return false when nothing was sent (no token)
     */
    boolean resend(Order order);
}
