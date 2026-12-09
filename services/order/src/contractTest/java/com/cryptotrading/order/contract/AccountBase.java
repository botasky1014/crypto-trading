package com.cryptotrading.order.contract;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;

import com.cryptotrading.api.order.CancelAllResponse;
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
 * Producer side of order's internal REST contracts with account (contracts/account, P6-T07): the generated tests
 * call the real controller, security rules and Problem Details through MockMvc with the services mocked. Requests
 * carry a token of account's service client with scope {@code internal.order}.
 */
@WebMvcTest(InternalOrderController.class)
@TestPropertySource(locations = "classpath:no-nacos.properties")
public abstract class AccountBase {

    @Autowired
    protected MockMvc mockMvc;

    @MockitoBean
    protected OrderService orderService;

    @MockitoBean
    protected CancelService cancelService;

    @BeforeEach
    void setUp() {
        RestAssuredMockMvc.mockMvc(mockMvc);
        RestAssuredMockMvc.postProcessors(jwt().jwt(token -> token.subject("service-account-svc-account"))
                .authorities(new SimpleGrantedAuthority("SCOPE_internal.order")));
        given(orderService.place(
                        eq("user-1"),
                        eq(UUID.fromString("5b0d3c8e-2f4a-3b6c-9d1e-7a8b9c0d1e2f")),
                        any(),
                        eq(OrderSource.RESET)))
                .willReturn(new OrderResponse(
                        2001,
                        "ct-2001",
                        "BTC/USD",
                        OrderSide.SELL,
                        OrderType.MARKET,
                        TimeInForce.IOC,
                        OrderSource.RESET,
                        new BigDecimal("0.5"),
                        null,
                        null,
                        OrderStatus.FILLED,
                        new BigDecimal("0.5"),
                        new BigDecimal("100"),
                        null,
                        Instant.parse("2026-12-09T10:00:00Z")));
        given(cancelService.cancelAll("user-1")).willReturn(new CancelAllResponse(2, 2));
    }

    @AfterEach
    void tearDown() {
        RestAssuredMockMvc.reset();
    }
}
