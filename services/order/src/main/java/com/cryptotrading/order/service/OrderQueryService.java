package com.cryptotrading.order.service;

import com.cryptotrading.common.web.paging.PageResponse;
import com.cryptotrading.order.model.dto.OrderDetailResponse;
import com.cryptotrading.order.model.dto.OrderResponse;
import com.cryptotrading.order.statemachine.OrderStatus;
import java.util.Collection;
import org.jspecify.annotations.Nullable;

/** The user's own orders (design.md 7.1, P5-T08); orders of other users do not exist for them. */
public interface OrderQueryService {

    /**
     * The user's orders, newest first.
     *
     * @param statuses only these statuses; all when empty
     * @param symbol only this pair (e.g. {@code BTC/USD}); all when null
     */
    PageResponse<OrderResponse> list(
            String userId, Collection<OrderStatus> statuses, @Nullable String symbol, int page, int size);

    /**
     * The order with its fills.
     *
     * @throws com.cryptotrading.common.core.error.BusinessException ORDER_NOT_FOUND when it is not the user's
     */
    OrderDetailResponse get(String userId, long orderId);
}
