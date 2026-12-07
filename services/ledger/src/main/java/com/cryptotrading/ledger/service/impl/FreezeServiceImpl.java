package com.cryptotrading.ledger.service.impl;

import com.cryptotrading.common.core.error.BusinessException;
import com.cryptotrading.ledger.exception.LedgerErrorCode;
import com.cryptotrading.ledger.model.Accounts;
import com.cryptotrading.ledger.model.dto.FreezeRequest;
import com.cryptotrading.ledger.model.dto.FreezeResponse;
import com.cryptotrading.ledger.model.dto.FreezeResult;
import com.cryptotrading.ledger.service.FreezeService;
import com.cryptotrading.ledger.service.LedgerService;
import org.springframework.stereotype.Service;

/** Checks the request (validated by the controller) and delegates to {@link LedgerService}. */
@Service
public class FreezeServiceImpl implements FreezeService {

    private final LedgerService ledger;

    public FreezeServiceImpl(LedgerService ledger) {
        this.ledger = ledger;
    }

    @Override
    public FreezeResponse freeze(FreezeRequest request) {
        long orderId = request.orderId();
        String userId = request.userId();
        if (Accounts.PLATFORM_USER_ID.equals(userId)) {
            throw new BusinessException(LedgerErrorCode.INVALID_ACCOUNT, "PLATFORM has no orders");
        }
        FreezeResult result = ledger.freeze(orderId, userId, request.asset(), request.amount());
        return new FreezeResponse(orderId, userId, result.asset(), result.amount(), result.created());
    }

    @Override
    public void release(long orderId) {
        ledger.unfreeze(orderId);
    }
}
