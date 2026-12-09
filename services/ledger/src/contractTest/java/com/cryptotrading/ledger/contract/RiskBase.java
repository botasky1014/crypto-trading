package com.cryptotrading.ledger.contract;

import static org.mockito.BDDMockito.given;

import com.cryptotrading.api.ledger.PortfolioSummaryResponse;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;

/**
 * Contracts with risk (contracts/risk, P7-T02): the portfolio summary R06 / R07 fall back to when the Redis cache is
 * missing. {@code user-trader} holds BTC and USD and lost money today; {@code user-new} holds nothing.
 */
public abstract class RiskBase extends LedgerContractBase {

    @BeforeEach
    void stubSummaries() {
        given(portfolioQueries.summary("user-trader"))
                .willReturn(new PortfolioSummaryResponse(
                        "user-trader",
                        new BigDecimal("1000"),
                        new BigDecimal("950.5"),
                        new BigDecimal("-120.25"),
                        LocalDate.parse("2026-12-09"),
                        Instant.parse("2026-12-09T08:00:00Z"),
                        Map.of("BTC", new BigDecimal("700.5"), "USD", new BigDecimal("250"))));
        given(portfolioQueries.summary("user-new"))
                .willReturn(new PortfolioSummaryResponse(
                        "user-new",
                        BigDecimal.ZERO,
                        BigDecimal.ZERO,
                        BigDecimal.ZERO,
                        LocalDate.parse("2026-12-09"),
                        Instant.parse("2026-12-09T08:00:00Z"),
                        Map.of()));
    }
}
