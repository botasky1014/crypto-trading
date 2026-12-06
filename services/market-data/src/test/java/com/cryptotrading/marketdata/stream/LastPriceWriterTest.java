package com.cryptotrading.marketdata.stream;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.StringRedisTemplate;

class LastPriceWriterTest {

    final StringRedisTemplate redis = mock(StringRedisTemplate.class);

    @SuppressWarnings("unchecked")
    final HashOperations<String, Object, Object> hashes = mock(HashOperations.class);

    final LastPriceWriter writer = new LastPriceWriter(redis);

    @BeforeEach
    void setUp() {
        given(redis.opsForHash()).willReturn(hashes);
    }

    @Test
    void writesTheNewestTradeOncePerFlush() {
        writer.record("BTC/USD", new BigDecimal("100"), Instant.parse("2026-12-06T12:00:01Z"));
        writer.record("BTC/USD", new BigDecimal("101.50"), Instant.parse("2026-12-06T12:00:02Z"));
        // Out of order: older than what is pending.
        writer.record("BTC/USD", new BigDecimal("99"), Instant.parse("2026-12-06T12:00:00Z"));

        writer.flush();
        writer.flush();

        verify(hashes).putAll("md:last:BTC/USD", Map.of("price", "101.50", "time", "2026-12-06T12:00:02Z"));
        verifyNoMoreInteractions(hashes);
    }

    @Test
    void failedWriteIsRetriedAtTheNextFlush() {
        willThrow(new QueryTimeoutException("redis down")).given(hashes).putAll(eq("md:last:ETH/USD"), anyMap());
        writer.record("ETH/USD", new BigDecimal("3000"), Instant.parse("2026-12-06T12:00:00Z"));

        writer.flush();
        writer.flush();

        verify(hashes, times(2)).putAll(eq("md:last:ETH/USD"), any());
    }

    @Test
    void clearDropsPendingPrices() {
        writer.record("SOL/USD", new BigDecimal("150"), Instant.parse("2026-12-06T12:00:00Z"));

        writer.clear();
        writer.flush();

        verifyNoMoreInteractions(hashes);
    }
}
