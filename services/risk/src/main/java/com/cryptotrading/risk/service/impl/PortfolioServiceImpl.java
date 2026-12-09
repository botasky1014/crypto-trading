package com.cryptotrading.risk.service.impl;

import com.cryptotrading.api.ledger.PortfolioSummaryResponse;
import com.cryptotrading.risk.client.LedgerPortfolioClient;
import com.cryptotrading.risk.config.RedisKeys;
import com.cryptotrading.risk.model.dto.PortfolioSnapshot;
import com.cryptotrading.risk.service.PortfolioService;
import com.cryptotrading.risk.service.PortfolioUnavailableException;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

/**
 * The portfolio figures of R06 / R07 (design.md 5.4.7, P7-T02): ledger's Redis cache {@code pf:summary:{userId}}
 * (10 s); when it is missing or incomplete, ledger's internal summary (which also refills the cache). A Redis error
 * propagates (the check fails with UNAVAILABLE, like the other rules); a failed ledger call throws
 * {@link PortfolioUnavailableException} (UNAVAILABLE too).
 */
@Service
class PortfolioServiceImpl implements PortfolioService {

    private static final Logger log = LoggerFactory.getLogger(PortfolioServiceImpl.class);

    private final StringRedisTemplate redis;
    private final LedgerPortfolioClient ledger;
    private final Clock clock;

    PortfolioServiceImpl(StringRedisTemplate redis, LedgerPortfolioClient ledger, ObjectProvider<Clock> clock) {
        this.redis = redis;
        this.ledger = ledger;
        this.clock = clock.getIfAvailable(Clock::systemUTC);
    }

    @Override
    public Optional<PortfolioSnapshot> find(String userId) {
        LocalDate today = LocalDate.now(clock.withZone(ZoneOffset.UTC));
        Map<Object, Object> cached = redis.opsForHash().entries(RedisKeys.summary(userId));
        PortfolioSnapshot snapshot = fromCache(cached, today);
        if (snapshot != null) {
            return Optional.of(snapshot);
        }
        PortfolioSummaryResponse summary;
        try {
            summary = ledger.summary(userId);
        } catch (RuntimeException e) {
            log.warn("Portfolio summary of user {} not available from ledger: {}", userId, e.toString());
            throw new PortfolioUnavailableException("Portfolio summary of user " + userId + " not available", e);
        }
        return Optional.of(new PortfolioSnapshot(
                summary.initialFunds(),
                loss(summary.realizedPnlToday(), summary.day(), today),
                summary.equity(),
                summary.assetValues()));
    }

    /** The snapshot of a complete cache entry; null for a missing or incomplete one (then ledger is asked). */
    static @Nullable PortfolioSnapshot fromCache(Map<Object, Object> fields, LocalDate today) {
        BigDecimal initialFunds = decimal(fields.get(RedisKeys.SUMMARY_INITIAL_FUNDS));
        BigDecimal equity = decimal(fields.get(RedisKeys.SUMMARY_EQUITY));
        BigDecimal realized = decimal(fields.get(RedisKeys.SUMMARY_REALIZED_PNL_TODAY));
        Object day = fields.get(RedisKeys.SUMMARY_DAY);
        if (initialFunds == null || equity == null || realized == null || day == null) {
            return null;
        }
        LocalDate summaryDay;
        try {
            summaryDay = LocalDate.parse(day.toString());
        } catch (RuntimeException e) {
            return null;
        }
        Map<String, BigDecimal> values = new HashMap<>();
        for (Map.Entry<Object, Object> field : fields.entrySet()) {
            String name = field.getKey().toString();
            if (name.startsWith(RedisKeys.SUMMARY_VALUE_PREFIX)) {
                BigDecimal value = decimal(field.getValue());
                if (value == null) {
                    return null;
                }
                values.put(name.substring(RedisKeys.SUMMARY_VALUE_PREFIX.length()), value);
            }
        }
        return new PortfolioSnapshot(initialFunds, loss(realized, summaryDay, today), equity, values);
    }

    /** Realized loss of today as a positive amount; a profit, or the profit of another day, is no loss. */
    private static BigDecimal loss(BigDecimal realizedPnl, LocalDate day, LocalDate today) {
        if (!day.equals(today) || realizedPnl.signum() >= 0) {
            return BigDecimal.ZERO;
        }
        return realizedPnl.negate();
    }

    private static @Nullable BigDecimal decimal(@Nullable Object value) {
        if (value == null) {
            return null;
        }
        try {
            return new BigDecimal(value.toString());
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
