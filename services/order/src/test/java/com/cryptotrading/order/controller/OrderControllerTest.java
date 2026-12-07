package com.cryptotrading.order.controller;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.cryptotrading.order.model.dto.OrderResponse;
import com.cryptotrading.order.model.dto.PlaceOrderRequest;
import com.cryptotrading.order.model.enums.OrderSide;
import com.cryptotrading.order.model.enums.OrderSource;
import com.cryptotrading.order.model.enums.OrderType;
import com.cryptotrading.order.model.enums.TimeInForce;
import com.cryptotrading.order.service.OrderService;
import com.cryptotrading.order.statemachine.OrderStatus;
import java.math.BigDecimal;
import java.time.Instant;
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
}
