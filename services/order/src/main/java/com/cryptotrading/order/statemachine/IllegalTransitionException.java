package com.cryptotrading.order.statemachine;

/** The event is not allowed in the order's current status. */
public class IllegalTransitionException extends RuntimeException {

    private final OrderStatus from;
    private final OrderEvent event;

    public IllegalTransitionException(OrderStatus from, OrderEvent event) {
        super("Event " + event + " is not allowed in status " + from);
        this.from = from;
        this.event = event;
    }

    public OrderStatus from() {
        return from;
    }

    public OrderEvent event() {
        return event;
    }
}
