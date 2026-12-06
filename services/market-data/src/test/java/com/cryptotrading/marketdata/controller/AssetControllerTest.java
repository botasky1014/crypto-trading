package com.cryptotrading.marketdata.controller;

import static org.mockito.BDDMockito.given;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.cryptotrading.marketdata.model.dto.AssetResponse;
import com.cryptotrading.marketdata.model.enums.AssetStatus;
import com.cryptotrading.marketdata.service.AssetService;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(AssetController.class)
@TestPropertySource(locations = "classpath:no-nacos.properties")
class AssetControllerTest {

    @Autowired
    MockMvc mockMvc;

    @MockitoBean
    AssetService assetService;

    @Test
    void listsSubscribedPairsWithAmountsAsPlainStrings() throws Exception {
        given(assetService.listSubscribed())
                .willReturn(List.of(new AssetResponse(
                        "BTC/USD",
                        AssetStatus.ACTIVE,
                        new BigDecimal("0.000022899000000000"),
                        new BigDecimal("1E-9"),
                        new BigDecimal("0.000000001"),
                        new BigDecimal("10"),
                        Instant.parse("2026-12-06T00:05:00Z"))));

        mockMvc.perform(get("/api/assets").with(jwt()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].symbol").value("BTC/USD"))
                .andExpect(jsonPath("$[0].status").value("ACTIVE"))
                .andExpect(jsonPath("$[0].minOrderSize").value("0.000022899000000000"))
                .andExpect(jsonPath("$[0].qtyIncrement").value("0.000000001"))
                .andExpect(jsonPath("$[0].priceIncrement").value("0.000000001"))
                .andExpect(jsonPath("$[0].minOrderNotional").value("10"))
                .andExpect(jsonPath("$[0].updatedAt").value("2026-12-06T00:05:00Z"));
    }

    @Test
    void requiresAToken() throws Exception {
        mockMvc.perform(get("/api/assets"))
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
    }
}
