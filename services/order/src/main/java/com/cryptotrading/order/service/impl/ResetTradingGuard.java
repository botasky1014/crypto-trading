package com.cryptotrading.order.service.impl;

import com.cryptotrading.order.model.enums.OrderSource;
import com.cryptotrading.order.model.enums.RejectReason;
import com.cryptotrading.order.service.UserTradingGuard;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

/**
 * Rejects the orders of a user whose account is being reset (P6-T06): account sets {@code account:status:{userId} =
 * RESETTING} when a reset starts and deletes it when the reset ends (design.md 6.3). The reset's own orders (source
 * RESET) pass. When Redis cannot be read the order is rejected with TRADING_BLOCKED, as with risk: no order without
 * the check.
 */
@Service
class ResetTradingGuard implements UserTradingGuard {

    static final String STATUS_KEY_PREFIX = "account:status:";

    private static final Logger log = LoggerFactory.getLogger(ResetTradingGuard.class);

    private final StringRedisTemplate redis;

    ResetTradingGuard(StringRedisTemplate redis) {
        this.redis = redis;
    }

    @Override
    public Optional<String> blockReason(String userId, OrderSource source) {
        if (source == OrderSource.RESET) {
            return Optional.empty();
        }
        try {
            return Boolean.TRUE.equals(redis.hasKey(STATUS_KEY_PREFIX + userId))
                    ? Optional.of(RejectReason.ACCOUNT_RESETTING.name())
                    : Optional.empty();
        } catch (DataAccessException e) {
            log.warn("Account status of {} not readable, order rejected: {}", userId, e.toString());
            return Optional.of(RejectReason.TRADING_BLOCKED.name());
        }
    }
}
