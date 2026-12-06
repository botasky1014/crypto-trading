package com.cryptotrading.marketdata.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import com.cryptotrading.common.core.error.BusinessException;
import com.cryptotrading.marketdata.converter.BarConverter;
import com.cryptotrading.marketdata.mapper.BarMapper;
import com.cryptotrading.marketdata.model.dto.BarResponse;
import com.cryptotrading.marketdata.model.entity.MarketBar;
import com.cryptotrading.marketdata.service.AssetService;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

class BarServiceImplTest {

    static final Instant NOW = Instant.parse("2026-12-07T12:00:30Z");

    final BarMapper mapper = mock(BarMapper.class);
    final AssetService assets = mock(AssetService.class);
    BarServiceImpl service;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        ObjectProvider<Clock> clock = mock(ObjectProvider.class);
        given(clock.getIfAvailable(any())).willReturn(Clock.fixed(NOW, ZoneOffset.UTC));
        BarConverter converter = bar -> new BarResponse(
                bar.getStartTime(),
                bar.getOpen(),
                bar.getHigh(),
                bar.getLow(),
                bar.getClose(),
                bar.getVolume(),
                null,
                null);
        service = new BarServiceImpl(mapper, converter, new Symbols(assets), clock);
        given(assets.find("BTC/USD")).willReturn(Optional.of(AssetServiceImplTest.response("BTC/USD")));
    }

    static MarketBar row(String start) {
        MarketBar bar = new MarketBar();
        bar.setStartTime(Instant.parse(start));
        bar.setOpen(BigDecimal.ONE);
        bar.setHigh(BigDecimal.ONE);
        bar.setLow(BigDecimal.ONE);
        bar.setClose(BigDecimal.ONE);
        bar.setVolume(BigDecimal.ONE);
        return bar;
    }

    @Test
    void defaultRangeIsTheLatestBarsOldestFirst() {
        given(mapper.selectMinutes("BTC/USD", NOW.minusSeconds(500 * 60), NOW, 500))
                .willReturn(List.of(row("2026-12-07T12:00:00Z"), row("2026-12-07T11:59:00Z")));

        List<BarResponse> bars = service.history("BTC-USD", "1m", null, null, null);

        assertThat(bars)
                .extracting(BarResponse::time)
                .containsExactly(Instant.parse("2026-12-07T11:59:00Z"), Instant.parse("2026-12-07T12:00:00Z"));
    }

    @Test
    void eachTimeframeReadsItsTable() {
        Instant from = Instant.parse("2026-12-01T00:00:00Z");
        Instant to = Instant.parse("2026-12-07T00:00:00Z");

        service.history("BTC-USD", "5m", from, to, 10);
        service.history("BTC-USD", "1h", from, to, 10);
        service.history("BTC-USD", "1d", from, to, 10);

        verify(mapper).selectAggregated("BTC/USD", "5m", from, to, 10);
        verify(mapper).selectAggregated("BTC/USD", "1h", from, to, 10);
        verify(mapper).selectDays("BTC/USD", from, to, 10);
    }

    @Test
    void defaultFromDependsOnTheTimeframe() {
        service.history("BTC-USD", "1d", null, null, 30);

        verify(mapper).selectDays(eq("BTC/USD"), eq(NOW.minusSeconds(30L * 86_400)), eq(NOW), anyInt());
    }

    @Test
    void invalidRequestsAreRejectedWithTheirCodes() {
        assertThatThrownBy(() -> service.history("BTC-USD", "2m", null, null, null))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> hasCode(e, "INVALID_TIMEFRAME"));
        assertThatThrownBy(() -> service.history("BTC-USD", "1m", null, null, 1501))
                .satisfies(e -> hasCode(e, "INVALID_TIME_RANGE"));
        assertThatThrownBy(() -> service.history("BTC-USD", "1m", NOW, NOW, null))
                .satisfies(e -> hasCode(e, "INVALID_TIME_RANGE"));
        assertThatThrownBy(() -> service.history("btc_usd", "1m", null, null, null))
                .satisfies(e -> hasCode(e, "INVALID_SYMBOL"));
        assertThatThrownBy(() -> service.history("XYZ-USD", "1m", null, null, null))
                .satisfies(e -> hasCode(e, "SYMBOL_NOT_FOUND"));
    }

    static void hasCode(Throwable error, String code) {
        assertThat(error).isInstanceOf(BusinessException.class);
        assertThat(((BusinessException) error).getErrorCode().code()).isEqualTo(code);
    }

    @Test
    void referencePriceIsTheCloseADayAgoOrTheFirstOpenAfterIt() {
        Instant dayBefore = NOW.minusSeconds(86_400);
        given(mapper.selectCloseAtOrBefore("BTC/USD", dayBefore)).willReturn(new BigDecimal("40000"));
        assertThat(service.referencePrice24h("BTC/USD", NOW)).contains(new BigDecimal("40000"));

        given(mapper.selectCloseAtOrBefore("ETH/USD", dayBefore)).willReturn(null);
        given(mapper.selectFirstOpenAfter("ETH/USD", dayBefore)).willReturn(new BigDecimal("3000"));
        assertThat(service.referencePrice24h("ETH/USD", NOW)).contains(new BigDecimal("3000"));

        assertThat(service.referencePrice24h("SOL/USD", NOW)).isEmpty();
    }
}
