package com.cryptotrading.order.service;

/** Submits FUNDS_FROZEN orders to Alpaca (design.md 5.3.2, 5.6; P5-T04). */
public interface SubmitService {

    /**
     * Handles the submit messages that are due, on any instance (rows are claimed with {@code SKIP LOCKED}).
     *
     * @return the number of messages claimed
     */
    int dispatchDue();
}
