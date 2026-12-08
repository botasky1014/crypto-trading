package com.cryptotrading.ledger.contract;

import static org.mockito.BDDMockito.given;

import com.cryptotrading.api.ledger.BalanceResponse;
import com.cryptotrading.api.ledger.FundingStatus;
import com.cryptotrading.api.ledger.ProvisionResponse;
import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;

/** Contracts with account (contracts/account): opening an account, funded or with PLATFORM short of USD. */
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
    }
}
