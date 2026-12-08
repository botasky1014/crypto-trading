package com.cryptotrading.order.controller;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.cryptotrading.common.core.error.BusinessException;
import com.cryptotrading.common.web.paging.PageResponse;
import com.cryptotrading.order.exception.OrderErrorCode;
import com.cryptotrading.order.model.dto.OrderDetailResponse;
import com.cryptotrading.order.model.dto.OrderFillResponse;
import com.cryptotrading.order.model.dto.OrderResponse;
import com.cryptotrading.order.model.dto.PlaceOrderRequest;
import com.cryptotrading.order.model.enums.OrderSide;
import com.cryptotrading.order.model.enums.OrderSource;
import com.cryptotrading.order.model.enums.OrderType;
import com.cryptotrading.order.model.enums.TimeInForce;
import com.cryptotrading.order.service.CancelService;
import com.cryptotrading.order.service.OrderQueryService;
import com.cryptotrading.order.service.OrderService;
import com.cryptotrading.order.statemachine.OrderStatus;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.JwtRequestPostProcessor;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(OrderController.class)
@TestPropertySource(locations = "classpath:no-nacos.properties")
class OrderControllerTest {

    static final String USER_ID = "8d3c5a4e-0b7f-4c1e-9a8b-2f6d1e0c3b4a";
    static final UUID KEY = UUID.fromString("5b1f3a52-7c3e-4f0d-9a51-0f1b2c3d4e5f");
    static final MediaType PROBLEM = MediaType.APPLICATION_PROBLEM_JSON;
    static final String LIMIT_BUY = """
            {"symbol": "BTC/USD", "side": "BUY", "type": "LIMIT", "tif": "GTC", "qty": "0.001", "limitPrice": "60000"}
            """;

    @Autowired
    MockMvc mockMvc;

    @MockitoBean
    OrderService orderService;

    @MockitoBean
    CancelService cancelService;

    @MockitoBean
    OrderQueryService queries;

    static JwtRequestPostProcessor alice() {
        return jwt().jwt(token -> token.subject(USER_ID).claim("preferred_username", "alice"));
    }

    static OrderResponse response(OrderStatus status, String rejectReason) {
        return new OrderResponse(
                42L,
                "ct-42",
                "BTC/USD",
                OrderSide.BUY,
                OrderType.LIMIT,
                TimeInForce.GTC,
                OrderSource.MANUAL,
                new BigDecimal("0.001"),
                null,
                new BigDecimal("60000"),
                status,
                BigDecimal.ZERO,
                null,
                rejectReason,
                Instant.parse("2026-12-07T08:00:00Z"));
    }

    @Test
    void placeReturnsAcceptedWithTheOrderOfTheTokenUser() throws Exception {
        PlaceOrderRequest expected = new PlaceOrderRequest(
                "BTC/USD",
                OrderSide.BUY,
                OrderType.LIMIT,
                TimeInForce.GTC,
                new BigDecimal("0.001"),
                null,
                new BigDecimal("60000"));
        given(orderService.place(eq(USER_ID), eq(KEY), eq(expected), eq(OrderSource.MANUAL)))
                .willReturn(response(OrderStatus.FUNDS_FROZEN, null));

        mockMvc.perform(post("/api/orders")
                        .with(alice())
                        .header("Idempotency-Key", KEY.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(LIMIT_BUY))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.orderId").value(42))
                .andExpect(jsonPath("$.clientOrderId").value("ct-42"))
                .andExpect(jsonPath("$.status").value("FUNDS_FROZEN"))
                .andExpect(jsonPath("$.qty").value("0.001"))
                .andExpect(jsonPath("$.rejectReason").doesNotExist());
    }

    @Test
    void rejectedOrderIsStillAccepted() throws Exception {
        given(orderService.place(eq(USER_ID), eq(KEY), any(), eq(OrderSource.MANUAL)))
                .willReturn(response(OrderStatus.REJECTED_LOCAL, "INSUFFICIENT_BALANCE"));

        mockMvc.perform(post("/api/orders")
                        .with(alice())
                        .header("Idempotency-Key", KEY.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(LIMIT_BUY))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.status").value("REJECTED_LOCAL"))
                .andExpect(jsonPath("$.rejectReason").value("INSUFFICIENT_BALANCE"));
    }

    @Test
    void missingIdempotencyKeyIsBadRequest() throws Exception {
        mockMvc.perform(post("/api/orders")
                        .with(alice())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(LIMIT_BUY))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(PROBLEM));
        verifyNoInteractions(orderService);
    }

    @Test
    void idempotencyKeyMustBeUuid() throws Exception {
        mockMvc.perform(post("/api/orders")
                        .with(alice())
                        .header("Idempotency-Key", "not-a-uuid")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(LIMIT_BUY))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(PROBLEM));
        verifyNoInteractions(orderService);
    }

    @Test
    void negativeQtyIsValidationProblem() throws Exception {
        mockMvc.perform(post("/api/orders")
                        .with(alice())
                        .header("Idempotency-Key", KEY.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"symbol": "BTC/USD", "side": "BUY", "type": "MARKET", "tif": "IOC", "qty": "-1"}
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.errors[0].field").value("qty"));
        verifyNoInteractions(orderService);
    }

    @Test
    void missingSideIsValidationProblem() throws Exception {
        mockMvc.perform(post("/api/orders")
                        .with(alice())
                        .header("Idempotency-Key", KEY.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"symbol": "BTC/USD", "type": "MARKET", "tif": "IOC", "qty": "1"}
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.errors[0].field").value("side"));
        verifyNoInteractions(orderService);
    }

    @Test
    void withoutTokenIsUnauthorized() throws Exception {
        mockMvc.perform(post("/api/orders")
                        .header("Idempotency-Key", KEY.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(LIMIT_BUY))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
        verifyNoInteractions(orderService);
    }

    @Test
    void cancelReturnsAcceptedWithTheOrderInCancelRequested() throws Exception {
        given(cancelService.cancel(USER_ID, 42L)).willReturn(response(OrderStatus.CANCEL_REQUESTED, null));

        mockMvc.perform(delete("/api/orders/42").with(alice()))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.status").value("CANCEL_REQUESTED"));
    }

    @Test
    void cancelErrorsArePreservedAsProblemDetails() throws Exception {
        given(cancelService.cancel(USER_ID, 7L))
                .willThrow(new BusinessException(OrderErrorCode.ORDER_NOT_FOUND, "Order 7 not found"));
        given(cancelService.cancel(USER_ID, 8L))
                .willThrow(new BusinessException(OrderErrorCode.ORDER_NOT_CANCELABLE, "Order 8 is FILLED"));

        mockMvc.perform(delete("/api/orders/7").with(alice()))
                .andExpect(status().isNotFound())
                .andExpect(content().contentTypeCompatibleWith(PROBLEM))
                .andExpect(jsonPath("$.code").value("ORDER_NOT_FOUND"));
        mockMvc.perform(delete("/api/orders/8").with(alice()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ORDER_NOT_CANCELABLE"));
    }

    @Test
    void listPassesTheFiltersOfTheTokenUser() throws Exception {
        given(queries.list(USER_ID, List.of(OrderStatus.ACCEPTED, OrderStatus.PARTIALLY_FILLED), "BTC/USD", 2, 10))
                .willReturn(new PageResponse<>(List.of(response(OrderStatus.ACCEPTED, null)), 2, 10, 11));

        mockMvc.perform(get("/api/orders")
                        .with(alice())
                        .param("status", "ACCEPTED", "PARTIALLY_FILLED")
                        .param("symbol", "BTC/USD")
                        .param("page", "2")
                        .param("size", "10"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].orderId").value(42))
                .andExpect(jsonPath("$.total").value(11));
    }

    @Test
    void listWithoutFiltersAsksForAllStatuses() throws Exception {
        given(queries.list(USER_ID, List.of(), null, 1, PageResponse.DEFAULT_SIZE))
                .willReturn(new PageResponse<>(List.of(), 1, PageResponse.DEFAULT_SIZE, 0));

        mockMvc.perform(get("/api/orders").with(alice())).andExpect(status().isOk());
    }

    @Test
    void invalidListParametersAreRejected() throws Exception {
        for (String[] param :
                new String[][] {{"status", "OPEN"}, {"symbol", "BTCUSD"}, {"page", "0"}, {"size", "101"}}) {
            mockMvc.perform(get("/api/orders").with(alice()).param(param[0], param[1]))
                    .andExpect(status().isBadRequest())
                    .andExpect(content().contentTypeCompatibleWith(PROBLEM));
        }
        verifyNoInteractions(queries);
    }

    @Test
    void detailReturnsTheFills() throws Exception {
        given(queries.get(USER_ID, 42L))
                .willReturn(new OrderDetailResponse(
                        response(OrderStatus.FILLED, null),
                        List.of(new OrderFillResponse(
                                new BigDecimal("0.001"),
                                new BigDecimal("60000"),
                                Instant.parse("2026-12-07T08:00:01Z"),
                                false))));

        mockMvc.perform(get("/api/orders/42").with(alice()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.order.status").value("FILLED"))
                .andExpect(jsonPath("$.fills[0].qty").value("0.001"))
                .andExpect(jsonPath("$.fills[0].recovered").value(false));
    }

    @Test
    void queriesNeedALogin() throws Exception {
        mockMvc.perform(get("/api/orders")).andExpect(status().isUnauthorized());
        mockMvc.perform(delete("/api/orders/42")).andExpect(status().isUnauthorized());
    }
}
