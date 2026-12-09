package com.cryptotrading.order.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import com.cryptotrading.order.model.enums.OrderSource;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;

class ResetTradingGuardTest {

    static final String USER = "u-1";
    static final String KEY = "account:status:" + USER;

    final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    final ResetTradingGuard guard = new ResetTradingGuard(redis);

    @Test
    void aUserWithoutStatusMayTrade() {
        given(redis.hasKey(KEY)).willReturn(false);

        assertThat(guard.blockReason(USER, OrderSource.MANUAL)).isEmpty();
    }

    @Test
    void ordersOfAResettingUserAreRejected() {
        given(redis.hasKey(KEY)).willReturn(true);

        assertThat(guard.blockReason(USER, OrderSource.MANUAL)).hasValue("ACCOUNT_RESETTING");
        assertThat(guard.blockReason(USER, OrderSource.STRATEGY)).hasValue("ACCOUNT_RESETTING");
    }

    @Test
    void theResetsOwnOrdersAreNotChecked() {
        assertThat(guard.blockReason(USER, OrderSource.RESET)).isEmpty();
        verifyNoInteractions(redis);
    }

    @Test
    void anUnreadableStatusRejectsTheOrder() {
        given(redis.hasKey(KEY)).willThrow(new RedisConnectionFailureException("down"));

        assertThat(guard.blockReason(USER, OrderSource.MANUAL)).hasValue("TRADING_BLOCKED");
    }
}
