package com.cryptotrading.order.service.impl;

import com.cryptotrading.common.kafka.outbox.EventOutbox;
import com.cryptotrading.order.model.entity.Order;
import com.cryptotrading.order.model.enums.OrderEventType;
import java.math.BigDecimal;
import java.time.Clock;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.mock.env.MockEnvironment;

/** Opens the package-private {@link OrderEventPublisher} to the contract tests (P5-T10), with a fixed clock. */
public final class ContractEventPublisher {

    private final OrderEventPublisher publisher;

    public ContractEventPublisher(EventOutbox outbox, Clock clock) {
        StaticListableBeanFactory beans = new StaticListableBeanFactory();
        beans.addBean("clock", clock);
        this.publisher = new OrderEventPublisher(
                outbox,
                new MockEnvironment().withProperty("spring.application.name", "order"),
                beans.getBeanProvider(Clock.class));
    }

    public void publish(Order order, OrderEventType type) {
        publisher.publish(order, type);
    }

    public void publishFill(Order order, BigDecimal fillQty, BigDecimal fillPrice) {
        publisher.publishFill(order, fillQty, fillPrice);
    }
}
