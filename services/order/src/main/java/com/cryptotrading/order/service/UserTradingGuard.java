package com.cryptotrading.order.service;

import java.util.Optional;

/**
 * Whether a user may place orders now (design.md 5.3.2: not while the account is being reset). The default allows
 * everyone; P6 implements the reset check (Redis {@code account:status:{userId}}).
 */
public interface UserTradingGuard {

    /** Empty when the user may trade, else the reject reason code. */
    Optional<String> blockReason(String userId);
}
