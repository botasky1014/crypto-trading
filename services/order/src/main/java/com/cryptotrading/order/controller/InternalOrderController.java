package com.cryptotrading.order.controller;

import com.cryptotrading.api.order.CancelAllResponse;
import com.cryptotrading.api.order.SystemOrderRequest;
import com.cryptotrading.api.order.SystemOrderResponse;
import com.cryptotrading.common.audit.AuditContext;
import com.cryptotrading.order.converter.SystemOrderConverter;
import com.cryptotrading.order.model.enums.OrderSource;
import com.cryptotrading.order.service.CancelService;
import com.cryptotrading.order.service.OrderService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Internal API for account's reset (design.md 5.1.2, 7.2, P6-T07) and strategy's order executor (P7-T09): service
 * clients with scope {@code internal.order} only (common-web); the gateway never routes {@code /internal}. Audited on
 * behalf of the user, as the system actor {@value #RESET_ACTOR} (reset orders, cancels) or {@value #STRATEGY_ACTOR}
 * (strategy orders).
 */
@RestController
@RequestMapping("/internal")
public class InternalOrderController {

    /** Actor of the audit records of a reset's orders and cancels (P6-T07). */
    static final String RESET_ACTOR = AuditContext.SYSTEM_PREFIX + "account-reset";

    /** Actor of the audit records of strategy orders (P7-T09). */
    static final String STRATEGY_ACTOR = AuditContext.SYSTEM_PREFIX + "strategy";

    private final OrderService orderService;
    private final CancelService cancelService;

    public InternalOrderController(OrderService orderService, CancelService cancelService) {
        this.orderService = orderService;
        this.cancelService = cancelService;
    }

    /** A system order; 202 with the order as it is now, like {@code POST /api/orders}. */
    @PostMapping("/orders")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public SystemOrderResponse place(@Valid @RequestBody SystemOrderRequest request) {
        OrderSource source = SystemOrderConverter.source(request);
        return AuditContext.callAsSystem(
                source == OrderSource.STRATEGY ? STRATEGY_ACTOR : RESET_ACTOR,
                () -> AuditContext.callOnBehalfOf(
                        request.userId(),
                        () -> SystemOrderConverter.toResponse(orderService.place(
                                request.userId(),
                                request.idempotencyKey(),
                                SystemOrderConverter.toPlaceRequest(request),
                                source))));
    }

    /** Requests the cancel of every open order of the user; repeat until {@code openOrders} is 0. */
    @PostMapping("/users/{userId}/cancel-all")
    public CancelAllResponse cancelAll(@PathVariable String userId) {
        return AuditContext.callAsSystem(
                RESET_ACTOR, () -> AuditContext.callOnBehalfOf(userId, () -> cancelService.cancelAll(userId)));
    }

    /** The cancel of one of the user's orders for a paused strategy (P7-T08); the order as it is now. */
    @PostMapping("/users/{userId}/orders/{orderId}/cancel")
    public SystemOrderResponse cancel(@PathVariable String userId, @PathVariable long orderId) {
        return AuditContext.callAsSystem(
                STRATEGY_ACTOR,
                () -> AuditContext.callOnBehalfOf(
                        userId, () -> SystemOrderConverter.toResponse(cancelService.cancelIfOpen(userId, orderId))));
    }
}
