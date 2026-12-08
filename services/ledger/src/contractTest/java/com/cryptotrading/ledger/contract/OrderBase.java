package com.cryptotrading.ledger.contract;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willThrow;

import com.cryptotrading.api.ledger.FreezeRequest;
import com.cryptotrading.api.ledger.FreezeResponse;
import com.cryptotrading.common.core.error.BusinessException;
import com.cryptotrading.ledger.exception.LedgerErrorCode;
import java.util.Objects;
import org.junit.jupiter.api.BeforeEach;

/**
 * Contracts with order (contracts/order): freezes of order's saga. The order id decides the outcome, as in the
 * contracts: 1003 is short of balance, freeze 1002 existed already, release of 2002 finds no freeze.
 */
public abstract class OrderBase extends LedgerContractBase {

    @BeforeEach
    void stubFreezes() {
        given(freezeService.freeze(any())).willAnswer(call -> {
            FreezeRequest request = call.getArgument(0);
            long orderId = Objects.requireNonNull(request.orderId());
            if (orderId == 1003) {
                throw new BusinessException(LedgerErrorCode.INSUFFICIENT_BALANCE, "Available USD is too low");
            }
            return new FreezeResponse(orderId, request.userId(), request.asset(), request.amount(), orderId != 1002);
        });
        willThrow(new BusinessException(LedgerErrorCode.FREEZE_NOT_FOUND, "No freeze for order 2002"))
                .given(freezeService)
                .release(2002);
    }
}
