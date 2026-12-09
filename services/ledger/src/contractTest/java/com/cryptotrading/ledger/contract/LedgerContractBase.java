package com.cryptotrading.ledger.contract;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;

import com.cryptotrading.ledger.controller.InternalAccountController;
import com.cryptotrading.ledger.controller.InternalFreezeController;
import com.cryptotrading.ledger.projection.controller.InternalPortfolioController;
import com.cryptotrading.ledger.projection.service.PortfolioQueryService;
import com.cryptotrading.ledger.service.AccountResetService;
import com.cryptotrading.ledger.service.BalanceQueryService;
import com.cryptotrading.ledger.service.FreezeService;
import com.cryptotrading.ledger.service.ProvisionService;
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
 * Producer side of ledger's internal REST contracts (P5-T10): the generated tests call the real controllers, security
 * rules and Problem Details through MockMvc, with the services mocked by the consumer's base class. Requests carry a
 * service token with scope {@code internal.ledger}, like order's, account's and risk's clients.
 */
@WebMvcTest({InternalFreezeController.class, InternalAccountController.class, InternalPortfolioController.class})
@TestPropertySource(locations = "classpath:no-nacos.properties")
public abstract class LedgerContractBase {

    @Autowired
    protected MockMvc mockMvc;

    @MockitoBean
    protected FreezeService freezeService;

    @MockitoBean
    protected ProvisionService provisionService;

    @MockitoBean
    protected AccountResetService resetService;

    @MockitoBean
    protected BalanceQueryService balanceQueries;

    @MockitoBean
    protected PortfolioQueryService portfolioQueries;

    @BeforeEach
    void setUpMockMvc() {
        RestAssuredMockMvc.mockMvc(mockMvc);
        RestAssuredMockMvc.postProcessors(jwt().jwt(token -> token.subject("service-account-svc-order"))
                .authorities(new SimpleGrantedAuthority("SCOPE_internal.ledger")));
    }

    @AfterEach
    void resetMockMvc() {
        RestAssuredMockMvc.reset();
    }
}
