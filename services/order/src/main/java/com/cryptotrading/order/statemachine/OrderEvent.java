package com.cryptotrading.order.statemachine;

/** What happens to an order (the edge labels of design.md 5.3.1). */
public enum OrderEvent {
    /** Risk rejected the order, the funds could not be frozen, or the account is being reset. */
    REJECT_LOCALLY,
    /** Risk passed and the funds are frozen. */
    FREEZE_FUNDS,
    /** The Outbox delivery starts submitting the order to Alpaca. */
    SUBMIT,
    /** Alpaca has the order: the submit response, a {@code new} trade update, or a query after UNKNOWN. */
    ACCEPT,
    /** Alpaca rejected the order. */
    REJECT,
    /** The submit timed out or failed on the network: Alpaca may or may not have the order. */
    SUBMIT_UNCERTAIN,
    /** A query after UNKNOWN found no order (404): submit again with the same client_order_id. */
    RESUBMIT,
    /** Part of the quantity is filled (cumulative quantity grows). */
    PARTIAL_FILL,
    /** The whole quantity is filled. */
    FILL,
    /** The user asked to cancel. */
    REQUEST_CANCEL,
    /** Alpaca canceled the order (user cancel, the unfilled rest of an IOC order, or an outside cancel). */
    CANCEL,
    /** The order expired at Alpaca. */
    EXPIRE
}
