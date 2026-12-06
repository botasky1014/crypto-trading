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

import com.cryptotrading.marketdata.service.BarService;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.StringRedisTemplate;

class LastPriceWriterTest {

    final StringRedisTemplate redis = mock(StringRedisTemplate.class);

    @SuppressWarnings("unchecked")
    final HashOperations<String, Object, Object> hashes = mock(HashOperations.class);

    final BarService bars = mock(BarService.class);
    final LastPriceWriter writer = new LastPriceWriter(redis, bars);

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
    void the24HourChangeIsAddedWhenAReferencePriceIsKnown() {
        Instant time = Instant.parse("2026-12-07T12:00:30Z");
        given(bars.referencePrice24h("BTC/USD", time))
                .willReturn(Optional.of(new BigDecimal("40000.000000000000000000")));
        writer.record("BTC/USD", new BigDecimal("41000.50"), time);

        writer.flush();

        verify(hashes)
                .putAll(
                        "md:last:BTC/USD",
                        Map.of(
                                "price", "41000.50",
                                "time", "2026-12-07T12:00:30Z",
                                "open24h", "40000",
                                "change24h", "1000.5",
                                "changePercent24h", "2.5012"));
    }

    @Test
    void referenceIsLookedUpOncePerMinute() {
        given(bars.referencePrice24h(org.mockito.ArgumentMatchers.eq("ETH/USD"), any()))
                .willReturn(Optional.of(new BigDecimal("3000")));
        writer.record("ETH/USD", new BigDecimal("3100"), Instant.parse("2026-12-07T12:00:01Z"));
        writer.flush();
        writer.record("ETH/USD", new BigDecimal("3101"), Instant.parse("2026-12-07T12:00:59Z"));
        writer.flush();
        writer.record("ETH/USD", new BigDecimal("3102"), Instant.parse("2026-12-07T12:01:00Z"));
        writer.flush();

        verify(bars, times(2)).referencePrice24h(org.mockito.ArgumentMatchers.eq("ETH/USD"), any());
    }

    @Test
    void missingReferenceIsLookedUpAgainAtTheNextFlush() {
        Instant time = Instant.parse("2026-12-07T12:00:01Z");
        given(bars.referencePrice24h("LTC/USD", time)).willReturn(Optional.empty(), Optional.of(new BigDecimal("50")));
        writer.record("LTC/USD", new BigDecimal("55"), time);
        writer.flush();
        writer.record("LTC/USD", new BigDecimal("55"), time);
        writer.flush();

        verify(hashes).putAll("md:last:LTC/USD", Map.of("price", "55", "time", "2026-12-07T12:00:01Z"));
        verify(hashes)
                .putAll(
                        "md:last:LTC/USD",
                        Map.of(
                                "price", "55",
                                "time", "2026-12-07T12:00:01Z",
                                "open24h", "50",
                                "change24h", "5",
                                "changePercent24h", "10.0000"));
    }

    @Test
    void clearDropsPendingPrices() {
        writer.record("SOL/USD", new BigDecimal("150"), Instant.parse("2026-12-06T12:00:00Z"));

        writer.clear();
        writer.flush();

        verifyNoMoreInteractions(hashes);
    }
}
