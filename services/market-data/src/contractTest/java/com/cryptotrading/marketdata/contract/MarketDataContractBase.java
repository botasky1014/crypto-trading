package com.cryptotrading.marketdata.contract;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;

import com.cryptotrading.marketdata.controller.InternalMarketController;
import com.cryptotrading.marketdata.service.BarService;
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
 * Producer side of market-data's internal REST contracts (P7-T05): the generated tests call the real controller,
 * security rules and Problem Details through MockMvc, with {@link BarService} mocked by the consumer's base class.
 * Requests carry a service token with scope {@code internal.market-data}, like strategy's client.
 */
@WebMvcTest(InternalMarketController.class)
@TestPropertySource(locations = "classpath:no-nacos.properties")
public abstract class MarketDataContractBase {

    @Autowired
    protected MockMvc mockMvc;

    @MockitoBean
    protected BarService bars;

    @BeforeEach
    void setUpMockMvc() {
        RestAssuredMockMvc.mockMvc(mockMvc);
        RestAssuredMockMvc.postProcessors(jwt().jwt(token -> token.subject("service-account-svc-strategy"))
                .authorities(new SimpleGrantedAuthority("SCOPE_internal.market-data")));
    }

    @AfterEach
    void resetMockMvc() {
        RestAssuredMockMvc.reset();
    }
}
