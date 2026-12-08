package com.cryptotrading.order.model.dto;

import java.util.List;

/** An order with its executions, oldest first ({@code GET /api/orders/{id}}). */
public record OrderDetailResponse(OrderResponse order, List<OrderFillResponse> fills) {

    public OrderDetailResponse {
        fills = List.copyOf(fills);
    }
}
