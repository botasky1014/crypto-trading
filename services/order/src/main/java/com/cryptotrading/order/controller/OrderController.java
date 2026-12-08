package com.cryptotrading.order.controller;

import com.cryptotrading.common.web.paging.PageResponse;
import com.cryptotrading.common.web.security.CurrentUser;
import com.cryptotrading.order.model.dto.OrderDetailResponse;
import com.cryptotrading.order.model.dto.OrderResponse;
import com.cryptotrading.order.model.dto.PlaceOrderRequest;
import com.cryptotrading.order.model.enums.OrderSource;
import com.cryptotrading.order.service.CancelService;
import com.cryptotrading.order.service.OrderQueryService;
import com.cryptotrading.order.service.OrderService;
import com.cryptotrading.order.statemachine.OrderStatus;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** The user's orders (design.md 7.1). */
@RestController
@RequestMapping("/api/orders")
public class OrderController {

    static final String IDEMPOTENCY_KEY = "Idempotency-Key";

    private final OrderService orderService;
    private final CancelService cancelService;
    private final OrderQueryService queries;

    public OrderController(OrderService orderService, CancelService cancelService, OrderQueryService queries) {
        this.orderService = orderService;
        this.cancelService = cancelService;
        this.queries = queries;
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

    @Operation(
            summary = "Cancel an order",
            description = "202 with the order in CANCEL_REQUESTED; the final status (CANCELED, or FILLED when the"
                    + " fills came first) follows from Alpaca's reports. Repeating it changes nothing. 404"
                    + " ORDER_NOT_FOUND for an order of someone else, 409 ORDER_NOT_CANCELABLE before Alpaca accepted"
                    + " the order or once it is final, 429 TOO_MANY_REQUESTS without an order token.")
    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public OrderResponse cancel(@PathVariable long id) {
        return cancelService.cancel(CurrentUser.get().id(), id);
    }

    @Operation(
            summary = "List my orders",
            description = "Newest first. status may be repeated (e.g. the open ones); symbol like BTC/USD.")
    @GetMapping
    public PageResponse<OrderResponse> list(
            @RequestParam(required = false) @Nullable List<OrderStatus> status,
            @RequestParam(required = false) @Nullable @Pattern(regexp = "[A-Za-z0-9]{1,16}/[A-Za-z0-9]{1,16}")
                    String symbol,
            @RequestParam(defaultValue = "1") @Min(1) int page,
            @RequestParam(defaultValue = "" + PageResponse.DEFAULT_SIZE) @Min(1) @Max(PageResponse.MAX_SIZE) int size) {
        return queries.list(CurrentUser.get().id(), status == null ? List.of() : status, symbol, page, size);
    }

    @Operation(summary = "One of my orders with its fills", description = "404 ORDER_NOT_FOUND for someone else's.")
    @GetMapping("/{id}")
    public OrderDetailResponse get(@PathVariable long id) {
        return queries.get(CurrentUser.get().id(), id);
    }
}
