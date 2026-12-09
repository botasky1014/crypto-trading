package com.cryptotrading.order.converter;

import com.cryptotrading.api.order.SystemOrderRequest;
import com.cryptotrading.api.order.SystemOrderResponse;
import com.cryptotrading.order.model.dto.OrderResponse;
import com.cryptotrading.order.model.dto.PlaceOrderRequest;
import com.cryptotrading.order.model.enums.OrderSide;
import com.cryptotrading.order.model.enums.OrderSource;
import com.cryptotrading.order.model.enums.OrderType;
import com.cryptotrading.order.model.enums.TimeInForce;

/** Between order's internal contract (libs/order-api) and its own DTOs. */
public final class SystemOrderConverter {

    private SystemOrderConverter() {}

    public static PlaceOrderRequest toPlaceRequest(SystemOrderRequest request) {
        return new PlaceOrderRequest(
                request.symbol(),
                OrderSide.valueOf(request.side()),
                OrderType.valueOf(request.type()),
                TimeInForce.valueOf(request.tif()),
                request.qty(),
                request.notional(),
                request.limitPrice());
    }

    public static OrderSource source(SystemOrderRequest request) {
        return OrderSource.valueOf(request.source());
    }

    public static SystemOrderResponse toResponse(OrderResponse order) {
        return new SystemOrderResponse(
                order.orderId(),
                order.status().name(),
                order.status().isFinal(),
                order.qty(),
                order.filledQty(),
                order.rejectReason());
    }
}
