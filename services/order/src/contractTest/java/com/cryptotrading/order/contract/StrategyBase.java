package com.cryptotrading.order.contract;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;

import com.cryptotrading.order.controller.InternalOrderController;
import com.cryptotrading.order.model.dto.OrderResponse;
import com.cryptotrading.order.model.enums.OrderSide;
import com.cryptotrading.order.model.enums.OrderSource;
import com.cryptotrading.order.model.enums.OrderType;
import com.cryptotrading.order.model.enums.TimeInForce;
import com.cryptotrading.order.service.CancelService;
import com.cryptotrading.order.service.OrderService;
import com.cryptotrading.order.statemachine.OrderStatus;
import io.restassured.module.mockmvc.RestAssuredMockMvc;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

/**
 * Producer side of order's internal REST contracts with strategy (contracts/strategy, P7-T09): the generated tests
 * call the real controller through MockMvc with the services mocked. Requests carry a token of strategy's service
 * client with scope {@code internal.order}.
 */
@WebMvcTest(InternalOrderController.class)
@TestPropertySource(locations = "classpath:no-nacos.properties")
public abstract class StrategyBase {

    @Autowired
    protected MockMvc mockMvc;

    @MockitoBean
    protected OrderService orderService;

    @MockitoBean
    protected CancelService cancelService;

    @BeforeEach
    void setUp() {
        RestAssuredMockMvc.mockMvc(mockMvc);
        RestAssuredMockMvc.postProcessors(jwt().jwt(token -> token.subject("service-account-svc-strategy"))
                .authorities(new SimpleGrantedAuthority("SCOPE_internal.order")));
        given(orderService.place(
                        eq("user-1"),
                        eq(UUID.fromString("7c1e4d2a-9b3f-3a5c-8d6e-1f2a3b4c5d6e")),
                        any(),
                        eq(OrderSource.STRATEGY)))
                .willReturn(new OrderResponse(
                        3001,
                        "ct-3001",
                        "BTC/USD",
                        OrderSide.BUY,
                        OrderType.MARKET,
                        TimeInForce.IOC,
                        OrderSource.STRATEGY,
                        null,
                        new BigDecimal("25"),
                        null,
                        OrderStatus.FUNDS_FROZEN,
                        BigDecimal.ZERO,
                        null,
                        null,
                        Instant.parse("2026-12-09T10:00:00Z")));
        given(cancelService.cancelIfOpen("user-1", 3002))
                .willReturn(new OrderResponse(
                        3002,
                        "ct-3002",
                        "BTC/USD",
                        OrderSide.BUY,
                        OrderType.LIMIT,
                        TimeInForce.GTC,
                        OrderSource.STRATEGY,
                        new BigDecimal("0.0005"),
                        null,
                        new BigDecimal("40000"),
                        OrderStatus.CANCEL_REQUESTED,
                        BigDecimal.ZERO,
                        null,
                        null,
                        Instant.parse("2026-12-09T10:00:00Z")));
    }

    @AfterEach
    void tearDown() {
        RestAssuredMockMvc.reset();
    }
}
