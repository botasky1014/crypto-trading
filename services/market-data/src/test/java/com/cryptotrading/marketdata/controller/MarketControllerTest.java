package com.cryptotrading.marketdata.controller;

import static org.mockito.BDDMockito.given;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.cryptotrading.common.core.error.BusinessException;
import com.cryptotrading.marketdata.exception.MarketDataErrorCode;
import com.cryptotrading.marketdata.model.dto.BarResponse;
import com.cryptotrading.marketdata.model.dto.MarketSnapshotResponse;
import com.cryptotrading.marketdata.model.dto.PriceLevelResponse;
import com.cryptotrading.marketdata.service.BarService;
import com.cryptotrading.marketdata.service.MarketSnapshotService;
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

@WebMvcTest(MarketController.class)
@TestPropertySource(locations = "classpath:no-nacos.properties")
class MarketControllerTest {

    @Autowired
    MockMvc mockMvc;

    @MockitoBean
    BarService bars;

    @MockitoBean
    MarketSnapshotService snapshots;

    @Test
    void barsWithParameters() throws Exception {
        Instant from = Instant.parse("2026-12-07T10:00:00Z");
        Instant to = Instant.parse("2026-12-07T11:00:00Z");
        given(bars.history("BTC-USD", "5m", from, to, 12))
                .willReturn(List.of(new BarResponse(
                        from,
                        new BigDecimal("45000.5"),
                        new BigDecimal("45100"),
                        new BigDecimal("44900"),
                        new BigDecimal("45050"),
                        new BigDecimal("0.00123"),
                        null,
                        7L)));

        mockMvc.perform(get("/api/market/BTC-USD/bars")
                        .param("tf", "5m")
                        .param("from", "2026-12-07T10:00:00Z")
                        .param("to", "2026-12-07T11:00:00Z")
                        .param("limit", "12")
                        .with(jwt()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].time").value("2026-12-07T10:00:00Z"))
                .andExpect(jsonPath("$[0].open").value("45000.5"))
                .andExpect(jsonPath("$[0].volume").value("0.00123"))
                .andExpect(jsonPath("$[0].vwap").isEmpty())
                .andExpect(jsonPath("$[0].tradeCount").value(7));
    }

    @Test
    void invalidTimeframeIsAProblem() throws Exception {
        given(bars.history("BTC-USD", "2m", null, null, null))
                .willThrow(new BusinessException(MarketDataErrorCode.INVALID_TIMEFRAME, "tf"));

        mockMvc.perform(get("/api/market/BTC-USD/bars").param("tf", "2m").with(jwt()))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("INVALID_TIMEFRAME"));
    }

    @Test
    void snapshot() throws Exception {
        given(snapshots.snapshot("ETH-USD"))
                .willReturn(new MarketSnapshotResponse(
                        "ETH/USD",
                        new BigDecimal("3010"),
                        Instant.parse("2026-12-07T12:00:00Z"),
                        new BigDecimal("3000"),
                        new BigDecimal("10"),
                        new BigDecimal("0.3333"),
                        List.of(new PriceLevelResponse(new BigDecimal("3009.5"), new BigDecimal("1.2"))),
                        List.of()));

        mockMvc.perform(get("/api/market/ETH-USD/snapshot").with(jwt()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.symbol").value("ETH/USD"))
                .andExpect(jsonPath("$.price").value("3010"))
                .andExpect(jsonPath("$.changePercent24h").value("0.3333"))
                .andExpect(jsonPath("$.bids[0].price").value("3009.5"))
                .andExpect(jsonPath("$.asks").isEmpty());
    }

    @Test
    void requiresAToken() throws Exception {
        mockMvc.perform(get("/api/market/BTC-USD/bars")).andExpect(status().isUnauthorized());
    }
}
