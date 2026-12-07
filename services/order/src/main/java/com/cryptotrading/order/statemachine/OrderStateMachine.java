package com.cryptotrading.order.statemachine;

import static com.cryptotrading.order.statemachine.OrderEvent.ACCEPT;
import static com.cryptotrading.order.statemachine.OrderEvent.CANCEL;
import static com.cryptotrading.order.statemachine.OrderEvent.EXPIRE;
import static com.cryptotrading.order.statemachine.OrderEvent.FILL;
import static com.cryptotrading.order.statemachine.OrderEvent.FREEZE_FUNDS;
import static com.cryptotrading.order.statemachine.OrderEvent.PARTIAL_FILL;
import static com.cryptotrading.order.statemachine.OrderEvent.REJECT;
import static com.cryptotrading.order.statemachine.OrderEvent.REJECT_LOCALLY;
import static com.cryptotrading.order.statemachine.OrderEvent.REQUEST_CANCEL;
import static com.cryptotrading.order.statemachine.OrderEvent.RESUBMIT;
import static com.cryptotrading.order.statemachine.OrderEvent.SUBMIT;
import static com.cryptotrading.order.statemachine.OrderEvent.SUBMIT_UNCERTAIN;
import static com.cryptotrading.order.statemachine.OrderStatus.ACCEPTED;
import static com.cryptotrading.order.statemachine.OrderStatus.CANCELED;
import static com.cryptotrading.order.statemachine.OrderStatus.CANCEL_REQUESTED;
import static com.cryptotrading.order.statemachine.OrderStatus.EXPIRED;
import static com.cryptotrading.order.statemachine.OrderStatus.FILLED;
import static com.cryptotrading.order.statemachine.OrderStatus.FUNDS_FROZEN;
import static com.cryptotrading.order.statemachine.OrderStatus.NEW;
import static com.cryptotrading.order.statemachine.OrderStatus.PARTIALLY_FILLED;
import static com.cryptotrading.order.statemachine.OrderStatus.REJECTED;
import static com.cryptotrading.order.statemachine.OrderStatus.REJECTED_LOCAL;
import static com.cryptotrading.order.statemachine.OrderStatus.SUBMITTING;
import static com.cryptotrading.order.statemachine.OrderStatus.UNKNOWN;
import static com.cryptotrading.order.statemachine.TransitionGuard.EXACT_STATUS;
import static com.cryptotrading.order.statemachine.TransitionGuard.FILL_PROGRESS;
import static com.cryptotrading.order.statemachine.TransitionGuard.FORWARD;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * The transition table of design.md 5.3.1, in one place. Anything not listed is illegal; final statuses have no
 * outgoing transitions. Stateless and thread-safe.
 */
public final class OrderStateMachine {

    /** Every legal transition, in the order of the diagram. */
    public static final List<Transition> TRANSITIONS = List.of(
            new Transition(NEW, REJECT_LOCALLY, REJECTED_LOCAL, FORWARD),
            new Transition(NEW, FREEZE_FUNDS, FUNDS_FROZEN, FORWARD),
            new Transition(FUNDS_FROZEN, SUBMIT, SUBMITTING, FORWARD),
            new Transition(SUBMITTING, ACCEPT, ACCEPTED, FORWARD),
            new Transition(SUBMITTING, REJECT, REJECTED, FORWARD),
            new Transition(SUBMITTING, SUBMIT_UNCERTAIN, UNKNOWN, FORWARD),
            new Transition(UNKNOWN, ACCEPT, ACCEPTED, FORWARD),
            new Transition(UNKNOWN, RESUBMIT, SUBMITTING, EXACT_STATUS),
            new Transition(ACCEPTED, PARTIAL_FILL, PARTIALLY_FILLED, FORWARD),
            new Transition(ACCEPTED, FILL, FILLED, FORWARD),
            new Transition(PARTIALLY_FILLED, PARTIAL_FILL, PARTIALLY_FILLED, FILL_PROGRESS),
            new Transition(PARTIALLY_FILLED, FILL, FILLED, FORWARD),
            new Transition(ACCEPTED, REQUEST_CANCEL, CANCEL_REQUESTED, FORWARD),
            new Transition(PARTIALLY_FILLED, REQUEST_CANCEL, CANCEL_REQUESTED, FORWARD),
            new Transition(CANCEL_REQUESTED, CANCEL, CANCELED, FORWARD),
            new Transition(CANCEL_REQUESTED, FILL, FILLED, FORWARD),
            new Transition(ACCEPTED, CANCEL, CANCELED, FORWARD),
            new Transition(ACCEPTED, EXPIRE, EXPIRED, FORWARD),
            new Transition(PARTIALLY_FILLED, CANCEL, CANCELED, FORWARD));

    private static final Map<OrderStatus, Map<OrderEvent, Transition>> TABLE = index();

    private OrderStateMachine() {}

    /**
     * The transition for {@code event} in status {@code from}.
     *
     * @throws IllegalTransitionException when the table has no such transition
     */
    public static Transition transition(OrderStatus from, OrderEvent event) {
        Transition transition = byEvent(from).get(event);
        if (transition == null) {
            throw new IllegalTransitionException(from, event);
        }
        return transition;
    }

    public static boolean isAllowed(OrderStatus from, OrderEvent event) {
        return byEvent(from).containsKey(event);
    }

    private static Map<OrderEvent, Transition> byEvent(OrderStatus from) {
        return Objects.requireNonNull(TABLE.get(from), "every status is in the table");
    }

    private static Map<OrderStatus, Map<OrderEvent, Transition>> index() {
        Map<OrderStatus, Map<OrderEvent, Transition>> table = new EnumMap<>(OrderStatus.class);
        for (OrderStatus status : OrderStatus.values()) {
            table.put(status, new EnumMap<>(OrderEvent.class));
        }
        for (Transition transition : TRANSITIONS) {
            if (Objects.requireNonNull(table.get(transition.from())).put(transition.event(), transition) != null) {
                throw new IllegalStateException("Duplicate transition " + transition);
            }
        }
        table.replaceAll((status, byEvent) -> Map.copyOf(byEvent));
        return Map.copyOf(table);
    }
}
