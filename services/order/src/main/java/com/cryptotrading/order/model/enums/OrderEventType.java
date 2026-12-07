package com.cryptotrading.order.model.enums;

/** {@code eventType} of the OrderEvent messages on {@code order.events} (design.md 6.2). */
public enum OrderEventType {
    ACCEPTED("OrderAccepted"),
    REJECTED("OrderRejected"),
    FILLED("OrderFilled"),
    CANCELED("OrderCanceled"),
    EXPIRED("OrderExpired");

    private final String eventName;

    OrderEventType(String eventName) {
        this.eventName = eventName;
    }

    /** The value of the event's {@code eventType} field. */
    public String eventName() {
        return eventName;
    }
}
