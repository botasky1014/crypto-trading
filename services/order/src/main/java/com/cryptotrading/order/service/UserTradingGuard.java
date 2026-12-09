package com.cryptotrading.order.service;

import com.cryptotrading.order.model.enums.OrderSource;
import java.util.Optional;

/**
 * Whether a user may place orders now (design.md 5.3.2, 5.1.2): not while the account is being reset (Redis
 * {@code account:status:{userId}}, written by account, P6-T06). Orders of the reset itself ({@link OrderSource#RESET})
 * are never blocked.
 */
public interface UserTradingGuard {

    /** Empty when the order may go on, else the reject reason code. */
    Optional<String> blockReason(String userId, OrderSource source);
}
