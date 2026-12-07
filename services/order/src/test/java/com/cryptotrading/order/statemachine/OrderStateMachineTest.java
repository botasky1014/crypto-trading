package com.cryptotrading.order.statemachine;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.cryptotrading.order.model.enums.OrderType;
import com.cryptotrading.order.model.enums.TimeInForce;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;

/** The transition table against design.md 5.3.1: every legal and every illegal (status, event) pair. */
class OrderStateMachineTest {

    /**
     * The edges of the design.md 5.3.1 diagram, written out independently of the table ("from -> to"). The test
     * fails when the table gains, loses or redirects an edge without the diagram changing too.
     */
    static final Set<String> DIAGRAM_EDGES = Set.of(
            "NEW -> REJECTED_LOCAL",
            "NEW -> FUNDS_FROZEN",
            "FUNDS_FROZEN -> SUBMITTING",
            "SUBMITTING -> ACCEPTED",
            "SUBMITTING -> REJECTED",
            "SUBMITTING -> UNKNOWN",
            "UNKNOWN -> ACCEPTED",
            "UNKNOWN -> SUBMITTING",
            "ACCEPTED -> PARTIALLY_FILLED",
            "ACCEPTED -> FILLED",
            "PARTIALLY_FILLED -> PARTIALLY_FILLED",
            "PARTIALLY_FILLED -> FILLED",
            "ACCEPTED -> CANCEL_REQUESTED",
            "PARTIALLY_FILLED -> CANCEL_REQUESTED",
            "CANCEL_REQUESTED -> CANCELED",
            "CANCEL_REQUESTED -> FILLED",
            "ACCEPTED -> CANCELED",
            "ACCEPTED -> EXPIRED",
            "PARTIALLY_FILLED -> CANCELED");

    static Stream<Transition> legalTransitions() {
        return OrderStateMachine.TRANSITIONS.stream();
    }

    static Stream<Arguments> illegalTransitions() {
        List<Arguments> illegal = new ArrayList<>();
        for (OrderStatus status : OrderStatus.values()) {
            for (OrderEvent event : OrderEvent.values()) {
                boolean legal =
                        OrderStateMachine.TRANSITIONS.stream().anyMatch(t -> t.from() == status && t.event() == event);
                if (!legal) {
                    illegal.add(Arguments.of(status, event));
                }
            }
        }
        return illegal.stream();
    }

    @Test
    void theTableHasExactlyTheEdgesOfTheDiagram() {
        Set<String> tableEdges = OrderStateMachine.TRANSITIONS.stream()
                .map(t -> t.from() + " -> " + t.to())
                .collect(Collectors.toSet());

        assertThat(tableEdges).isEqualTo(DIAGRAM_EDGES);
        assertThat(OrderStateMachine.TRANSITIONS).hasSize(DIAGRAM_EDGES.size());
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("legalTransitions")
    void everyLegalTransitionLeadsToItsTarget(Transition expected) {
        assertThat(OrderStateMachine.isAllowed(expected.from(), expected.event()))
                .isTrue();
        assertThat(OrderStateMachine.transition(expected.from(), expected.event()))
                .isEqualTo(expected);
    }

    @ParameterizedTest(name = "{0} + {1}")
    @MethodSource("illegalTransitions")
    void everyOtherPairIsRejected(OrderStatus from, OrderEvent event) {
        assertThat(OrderStateMachine.isAllowed(from, event)).isFalse();
        assertThatThrownBy(() -> OrderStateMachine.transition(from, event))
                .isInstanceOfSatisfying(IllegalTransitionException.class, e -> {
                    assertThat(e.from()).isEqualTo(from);
                    assertThat(e.event()).isEqualTo(event);
                });
    }

    @Test
    void illegalPairsAreTheRestOfAllPairs() {
        assertThat(illegalTransitions().count())
                .isEqualTo((long) OrderStatus.values().length * OrderEvent.values().length
                        - OrderStateMachine.TRANSITIONS.size());
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("legalTransitions")
    void statusOnlyMovesForward(Transition transition) {
        switch (transition.guard()) {
            case FORWARD ->
                assertThat(transition.to().rank())
                        .isGreaterThan(transition.from().rank());
            // The two exceptions decided for P5-T02, each protected by its own guard.
            case EXACT_STATUS ->
                assertThat(transition.from() + " -> " + transition.to()).isEqualTo("UNKNOWN -> SUBMITTING");
            case FILL_PROGRESS ->
                assertThat(transition.from() + " -> " + transition.to())
                        .isEqualTo("PARTIALLY_FILLED -> PARTIALLY_FILLED");
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = OrderStatus.class,
            names = {"REJECTED_LOCAL", "REJECTED", "FILLED", "CANCELED", "EXPIRED"})
    void finalStatusesHaveTheHighestRankAndNoWayOut(OrderStatus status) {
        assertThat(status.isFinal()).isTrue();
        assertThat(status.rank()).isEqualTo(OrderStatus.FINAL_RANK);
        assertThat(Arrays.stream(OrderEvent.values()).filter(e -> OrderStateMachine.isAllowed(status, e)))
                .isEmpty();
    }

    @Test
    void nonFinalStatusesRankBelowTheFinalOnes() {
        assertThat(Arrays.stream(OrderStatus.values()).filter(s -> !s.isFinal()))
                .allSatisfy(s -> assertThat(s.rank()).isLessThan(OrderStatus.FINAL_RANK));
    }

    @Test
    void onlyMarketAndLimitOrdersAndOnlyGtcAndIoc() {
        assertThat(OrderType.values()).containsExactly(OrderType.MARKET, OrderType.LIMIT);
        assertThat(TimeInForce.values()).containsExactly(TimeInForce.GTC, TimeInForce.IOC);
    }
}
