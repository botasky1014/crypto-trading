package com.cryptotrading.ledger.contract;

import static org.mockito.BDDMockito.given;

import com.cryptotrading.api.ledger.BalanceResponse;
import com.cryptotrading.api.ledger.FundingStatus;
import com.cryptotrading.api.ledger.ProvisionResponse;
import com.cryptotrading.api.ledger.ResetAccountResponse;
import com.cryptotrading.common.core.error.BusinessException;
import com.cryptotrading.ledger.exception.LedgerErrorCode;
import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;

/**
 * Contracts with account (contracts/account): opening an account, funded or with PLATFORM short of USD; the
 * balances and the reset (P6-T07).
 */
public abstract class AccountBase extends LedgerContractBase {

    @BeforeEach
    void stubProvision() {
        given(provisionService.provision("user-funded"))
                .willReturn(new ProvisionResponse(
                        "user-funded",
                        FundingStatus.FUNDED,
                        true,
                        List.of(new BalanceResponse("USD", new BigDecimal("1000"), BigDecimal.ZERO))));
        given(provisionService.provision("user-short"))
                .willReturn(new ProvisionResponse(
                        "user-short",
                        FundingStatus.INSUFFICIENT_PLATFORM_FUNDS,
                        false,
                        List.of(new BalanceResponse("USD", BigDecimal.ZERO, BigDecimal.ZERO))));
        given(balanceQueries.balances("user-funded"))
                .willReturn(List.of(
                        new BalanceResponse("BTC", new BigDecimal("0.5"), BigDecimal.ZERO),
                        new BalanceResponse("USD", new BigDecimal("400.5"), BigDecimal.ZERO)));
        given(resetService.reset("user-funded", "7"))
                .willReturn(new ResetAccountResponse(
                        "user-funded",
                        FundingStatus.FUNDED,
                        List.of(
                                new BalanceResponse("BTC", BigDecimal.ZERO, BigDecimal.ZERO),
                                new BalanceResponse("USD", new BigDecimal("1000"), BigDecimal.ZERO))));
        given(resetService.reset("user-frozen", "8"))
                .willThrow(new BusinessException(LedgerErrorCode.RESET_NOT_READY, "Balances are still frozen"));
    }
}
