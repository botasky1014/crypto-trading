package com.cryptotrading.order.service.impl;

import com.cryptotrading.order.mapper.OrderMapper;
import com.cryptotrading.order.model.entity.Order;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Registers the per-order counters at 0 for every label set (symbol, side, type, source) found in the orders table
 * when the service is ready. A counter created by its first order starts at 1, and Prometheus' {@code increase()}
 * never sees that first increment, so after every restart the dashboards would miss one order or fill per label set.
 * Only the very first order of a new label set is still missed.
 */
@Component
class OrderSeriesRegistration {

    private static final Logger log = LoggerFactory.getLogger(OrderSeriesRegistration.class);

    private final OrderMapper orders;
    private final OrderMetrics metrics;

    OrderSeriesRegistration(OrderMapper orders, OrderMetrics metrics) {
        this.orders = orders;
        this.metrics = metrics;
    }

    @EventListener(ApplicationReadyEvent.class)
    void registerSeenLabels() {
        try {
            List<Order> labels = orders.selectMetricLabels();
            labels.forEach(metrics::register);
            log.info("Registered the order metrics of {} label sets", labels.size());
        } catch (RuntimeException e) {
            // Only the first increment per label set is lost; the service runs on.
            log.warn("Could not register the order metrics of known label sets", e);
        }
    }
}
