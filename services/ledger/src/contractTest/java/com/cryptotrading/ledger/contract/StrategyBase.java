package com.cryptotrading.ledger.contract;

import static org.mockito.BDDMockito.given;

import com.cryptotrading.api.ledger.BalanceResponse;
import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;

/**
 * Contracts with strategy (contracts/strategy, P7-T09): the balances the order executor caps a sell with.
 */
public abstract class StrategyBase extends LedgerContractBase {

    @BeforeEach
    void stubBalances() {
        given(balanceQueries.balances("user-1"))
                .willReturn(List.of(
                        new BalanceResponse("BTC", new BigDecimal("0.0024937"), BigDecimal.ZERO),
                        new BalanceResponse("USD", new BigDecimal("975"), new BigDecimal("25"))));
    }
}
