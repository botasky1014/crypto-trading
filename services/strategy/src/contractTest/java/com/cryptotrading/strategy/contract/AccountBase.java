package com.cryptotrading.strategy.contract;

import static org.mockito.BDDMockito.given;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;

import com.cryptotrading.strategy.controller.InternalStrategyController;
import com.cryptotrading.strategy.service.StrategyService;
import io.restassured.module.mockmvc.RestAssuredMockMvc;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

/**
 * Producer side of strategy's internal contracts with account (contracts/account, P7-T09): the generated tests call
 * the real controller and security rules through MockMvc with the service mocked. Requests carry a token of account's
 * service client with scope {@code internal.strategy}.
 */
@WebMvcTest(InternalStrategyController.class)
@TestPropertySource(locations = "classpath:no-nacos.properties")
public abstract class AccountBase {

    @Autowired
    protected MockMvc mockMvc;

    @MockitoBean
    protected StrategyService strategies;

    @BeforeEach
    void setUp() {
        RestAssuredMockMvc.mockMvc(mockMvc);
        RestAssuredMockMvc.postProcessors(jwt().jwt(token -> token.subject("service-account-svc-account"))
                .authorities(new SimpleGrantedAuthority("SCOPE_internal.strategy")));
        given(strategies.pauseAll("user-1")).willReturn(2);
    }

    @AfterEach
    void tearDown() {
        RestAssuredMockMvc.reset();
    }
}
