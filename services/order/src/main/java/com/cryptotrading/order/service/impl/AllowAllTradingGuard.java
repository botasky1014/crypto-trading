package com.cryptotrading.order.service.impl;

import com.cryptotrading.order.service.UserTradingGuard;
import java.util.Optional;
import org.springframework.stereotype.Service;

/** P5: nobody is blocked. P6 replaces it with the account reset check. */
@Service
class AllowAllTradingGuard implements UserTradingGuard {

    @Override
    public Optional<String> blockReason(String userId) {
        return Optional.empty();
    }
}
