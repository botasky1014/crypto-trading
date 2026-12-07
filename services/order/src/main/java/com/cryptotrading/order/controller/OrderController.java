package com.cryptotrading.order.controller;

import com.cryptotrading.common.web.security.CurrentUser;
import com.cryptotrading.order.model.dto.OrderResponse;
import com.cryptotrading.order.model.dto.PlaceOrderRequest;
import com.cryptotrading.order.model.enums.OrderSource;
import com.cryptotrading.order.service.OrderService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** The user's orders (design.md 7.1). */
@RestController
@RequestMapping("/api/orders")
public class OrderController {

    static final String IDEMPOTENCY_KEY = "Idempotency-Key";

    private final OrderService orderService;

    public OrderController(OrderService orderService) {
        this.orderService = orderService;
    }

    @Operation(
            summary = "Place an order",
            description = "Always 202 with the order: FUNDS_FROZEN when it is queued for Alpaca, REJECTED_LOCAL with"
                    + " rejectReason when risk, R08 or the freeze refused it. A repeated Idempotency-Key returns the"
                    + " first request's order as it is now.")
    @PostMapping
    @ResponseStatus(HttpStatus.ACCEPTED)
    public OrderResponse place(
            @Parameter(description = "UUID chosen by the client, the same for retries of one order")
                    @RequestHeader(IDEMPOTENCY_KEY)
                    UUID idempotencyKey,
            @Valid @RequestBody PlaceOrderRequest request) {
        return orderService.place(CurrentUser.get().id(), idempotencyKey, request, OrderSource.MANUAL);
    }
}
