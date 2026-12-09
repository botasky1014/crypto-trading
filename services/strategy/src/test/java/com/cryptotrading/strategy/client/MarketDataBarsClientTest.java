package com.cryptotrading.strategy.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;

import com.cryptotrading.api.marketdata.BarResponse;
import com.cryptotrading.api.marketdata.MarketDataInternalApi;
import com.cryptotrading.strategy.model.dto.BarData;
import com.cryptotrading.strategy.model.enums.BarTimeframe;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;

class MarketDataBarsClientTest {

    static final Instant NOW = Instant.parse("2026-12-09T12:00:00Z");

    final MarketDataInternalApi api = mock(MarketDataInternalApi.class);
    final MarketDataBarsClient client = new MarketDataBarsClient(api, Clock.fixed(NOW, ZoneOffset.UTC));

    static BarResponse bar(Instant time) {
        return new BarResponse(
                time, BigDecimal.ONE, BigDecimal.TEN, BigDecimal.ONE, BigDecimal.TWO, BigDecimal.ONE, null, null);
    }

    @Test
    void aShortGapIsOnePageUpToNow() {
        Instant from = NOW.minus(Duration.ofMinutes(10));
        given(api.bars("BTC-USD", "5m", from, null, 1500)).willReturn(List.of(bar(from), bar(from.plusSeconds(300))));

        List<BarData> bars = client.since("BTC/USD", BarTimeframe.M5, from);

        assertThat(bars).extracting(BarData::start).containsExactly(from, from.plusSeconds(300));
        assertThat(bars.getFirst().symbol()).isEqualTo("BTC/USD");
        assertThat(bars.getFirst().timeframe()).isEqualTo(BarTimeframe.M5);
    }

    @Test
    void aLongGapIsReadInWindowsOfAtMostOnePage() {
        // 2 days of minute bars: 2880 bars, read as [from, +1500m), [+1500m, +3000m) -> open end.
        Instant from = NOW.minus(Duration.ofDays(2));
        Instant second = from.plus(Duration.ofHours(25));
        given(api.bars("BTC-USD", "1m", from, second, 1500)).willReturn(List.of(bar(from)));
        given(api.bars(eq("BTC-USD"), eq("1m"), eq(second), isNull(), eq(1500))).willReturn(List.of(bar(second)));

        List<BarData> bars = client.since("BTC/USD", BarTimeframe.M1, from);

        assertThat(bars).extracting(BarData::start).containsExactly(from, second);
        verify(api).bars("BTC-USD", "1m", from, second, 1500);
        verify(api).bars("BTC-USD", "1m", second, null, 1500);
        verifyNoMoreInteractions(api);
    }

    @Test
    void theLatestBarsAreCappedAtOnePage() {
        given(api.bars(any(), any(), any(), any(), any())).willReturn(List.of());

        client.latest("ETH/USD", BarTimeframe.H1, 5000);

        verify(api).bars("ETH-USD", "1h", null, null, 1500);
    }
}
