package com.cryptotrading.order.service;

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
     * Sends the cancel of a CANCEL_REQUESTED order again (Alpaca still shows it open), with a global ORDER token.
     *
     * @return false when nothing was sent (no token)
     */
    boolean resend(Order order);
}
