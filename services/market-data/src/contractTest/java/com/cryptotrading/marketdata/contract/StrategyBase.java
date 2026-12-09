package com.cryptotrading.marketdata.contract;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.BDDMockito.given;

import com.cryptotrading.api.marketdata.BarResponse;
import com.cryptotrading.common.core.error.BusinessException;
import com.cryptotrading.marketdata.exception.MarketDataErrorCode;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;

/**
 * Contracts with strategy (contracts/strategy, P7-T05): the bars an instance missed since its snapshot. Two 5-minute
 * bars of BTC-USD from 08:00; {@code DOGE-USD} is not a known pair.
 */
public abstract class StrategyBase extends MarketDataContractBase {

    @BeforeEach
    void stubBars() {
        given(bars.history(eq("BTC-USD"), eq("5m"), eq(Instant.parse("2026-12-09T08:00:00Z")), isNull(), eq(1500)))
                .willReturn(List.of(
                        new BarResponse(
                                Instant.parse("2026-12-09T08:00:00Z"),
                                new BigDecimal("90000.5"),
                                new BigDecimal("90100"),
                                new BigDecimal("89950"),
                                new BigDecimal("90050.25"),
                                new BigDecimal("1.25"),
                                new BigDecimal("90020.1"),
                                42L),
                        new BarResponse(
                                Instant.parse("2026-12-09T08:05:00Z"),
                                new BigDecimal("90050.25"),
                                new BigDecimal("90080"),
                                new BigDecimal("90000"),
                                new BigDecimal("90010"),
                                new BigDecimal("0.5"),
                                null,
                                null)));
        given(bars.history(eq("DOGE-USD"), any(), any(), any(), any()))
                .willThrow(new BusinessException(MarketDataErrorCode.SYMBOL_NOT_FOUND, "Unknown pair: DOGE-USD"));
    }
}
