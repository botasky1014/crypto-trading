package com.cryptotrading.order.statemachine;

/** One edge of the state machine: {@code from} becomes {@code to} on {@code event}, protected by {@code guard}. */
public record Transition(OrderStatus from, OrderEvent event, OrderStatus to, TransitionGuard guard) {}
