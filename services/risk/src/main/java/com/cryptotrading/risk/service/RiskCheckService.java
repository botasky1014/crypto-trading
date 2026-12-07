package com.cryptotrading.risk.service;

import com.cryptotrading.risk.model.dto.CheckResult;
import com.cryptotrading.risk.model.dto.OrderCheck;
import java.util.function.BooleanSupplier;

/** Runs the rules of design.md 5.5 against an order. */
public interface RiskCheckService {

    /**
     * Checks the rules in order (R01 ... R07; R01-R03 for RESET orders) and stops at the first that fails.
     *
     * @param expired the caller's deadline: checked before every rule, so a caller that has given up gets no
     *     further Redis work done for it
     * @throws DeadlineExceededException when {@code expired} turns true during the check
     */
    CheckResult check(OrderCheck order, BooleanSupplier expired);
}
