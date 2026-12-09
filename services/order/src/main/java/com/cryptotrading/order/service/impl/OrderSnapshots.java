package com.cryptotrading.order.service.impl;

import com.cryptotrading.common.audit.AuditSnapshotProvider;
import com.cryptotrading.order.converter.OrderConverter;
import com.cryptotrading.order.mapper.OrderMapper;
import com.cryptotrading.order.model.entity.Order;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

/** Before / after snapshots of {@code ORDER} audit records: the order as the API shows it (with its source). */
@Component
public class OrderSnapshots implements AuditSnapshotProvider {

    /** Resource type of an order; resource id = order id. */
    public static final String ORDER = "ORDER";

    private final OrderMapper orders;

    public OrderSnapshots(OrderMapper orders) {
        this.orders = orders;
    }

    @Override
    public String resourceType() {
        return ORDER;
    }

    @Override
    public @Nullable Object snapshot(String resourceId) {
        Order order = orders.selectById(Long.parseLong(resourceId));
        return order == null ? null : OrderConverter.toResponse(order);
    }
}
