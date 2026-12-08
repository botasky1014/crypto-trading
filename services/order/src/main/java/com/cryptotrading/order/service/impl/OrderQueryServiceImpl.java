package com.cryptotrading.order.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.cryptotrading.common.core.error.BusinessException;
import com.cryptotrading.common.web.paging.PageResponse;
import com.cryptotrading.order.converter.OrderConverter;
import com.cryptotrading.order.exception.OrderErrorCode;
import com.cryptotrading.order.mapper.OrderFillMapper;
import com.cryptotrading.order.mapper.OrderMapper;
import com.cryptotrading.order.model.dto.OrderDetailResponse;
import com.cryptotrading.order.model.dto.OrderResponse;
import com.cryptotrading.order.model.entity.Order;
import com.cryptotrading.order.model.entity.OrderFill;
import com.cryptotrading.order.service.OrderQueryService;
import com.cryptotrading.order.statemachine.OrderStatus;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;

/** Reads only the user's rows: every query has {@code user_id = sub} (index orders_user_idx). */
@Service
class OrderQueryServiceImpl implements OrderQueryService {

    private final OrderMapper orders;
    private final OrderFillMapper fills;

    OrderQueryServiceImpl(OrderMapper orders, OrderFillMapper fills) {
        this.orders = orders;
        this.fills = fills;
    }

    @Override
    public PageResponse<OrderResponse> list(
            String userId, Collection<OrderStatus> statuses, @Nullable String symbol, int page, int size) {
        String pair = symbol == null ? null : symbol.strip().toUpperCase(Locale.ROOT);
        LambdaQueryWrapper<Order> query = new LambdaQueryWrapper<Order>()
                .eq(Order::getUserId, userId)
                .in(!statuses.isEmpty(), Order::getStatus, statuses)
                .eq(pair != null, Order::getSymbol, pair)
                .orderByDesc(Order::getId);
        Page<Order> result = orders.selectPage(Page.of(page, size), query);
        List<OrderResponse> items =
                result.getRecords().stream().map(OrderConverter::toResponse).toList();
        return new PageResponse<>(items, page, size, result.getTotal());
    }

    @Override
    public OrderDetailResponse get(String userId, long orderId) {
        Order order = orders.selectById(orderId);
        if (order == null || !userId.equals(order.getUserId())) {
            throw new BusinessException(OrderErrorCode.ORDER_NOT_FOUND, "Order " + orderId + " not found");
        }
        List<OrderFill> executions = fills.selectList(new LambdaQueryWrapper<OrderFill>()
                .eq(OrderFill::getOrderId, orderId)
                .orderByAsc(OrderFill::getFilledAt)
                .orderByAsc(OrderFill::getId));
        return new OrderDetailResponse(
                OrderConverter.toResponse(order),
                executions.stream().map(OrderConverter::toFillResponse).toList());
    }
}
