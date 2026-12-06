package com.cryptotrading.marketdata.stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.cryptotrading.alpaca.model.Symbol;
import com.cryptotrading.alpaca.model.marketdata.Bar;
import com.cryptotrading.alpaca.model.stream.MinuteBar;
import com.cryptotrading.common.leader.LeaderState;
import com.cryptotrading.marketdata.client.AlpacaBarsClient;
import com.cryptotrading.marketdata.config.MarketDataProperties;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;

class BarBackfillTest {

    static final Instant NOW = Instant.parse("2026-12-07T12:10:30Z");

    final AlpacaBarsClient alpaca = mock(AlpacaBarsClient.class);
    final MarketDataPublisher publisher = mock(MarketDataPublisher.class);
    final LastBarTimes lastBarTimes = mock(LastBarTimes.class);
    final LeaderState leader = mock(LeaderState.class);
    final MarketDataProperties properties = new MarketDataProperties();
    final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    BarBackfill backfill;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        ObjectProvider<Clock> clock = mock(ObjectProvider.class);
        given(clock.getIfAvailable(any())).willReturn(Clock.fixed(NOW, ZoneOffset.UTC));
        backfill = new BarBackfill(alpaca, publisher, lastBarTimes, leader, properties, meters, clock);
        given(leader.epoch()).willReturn(OptionalLong.of(7));
        given(publisher.publishBackfilledBar(any())).willReturn(true);
    }

    static Bar bar(String start) {
        return new Bar(
                Instant.parse(start),
                BigDecimal.ONE,
                BigDecimal.TWO,
                BigDecimal.ONE,
                BigDecimal.TWO,
                BigDecimal.TEN,
                3L,
                BigDecimal.ONE);
    }

    @Test
    void fillsFromAfterTheLastBarToTheLastCompleteMinute() {
        given(alpaca.minuteBars(
                        Symbol.parse("BTC/USD"),
                        Instant.parse("2026-12-07T12:01:00Z"),
                        Instant.parse("2026-12-07T12:09:00Z")))
                .willReturn(List.of(bar("2026-12-07T12:01:00Z"), bar("2026-12-07T12:02:00Z")));

        Map<String, Integer> sent = backfill.backfill(Map.of("BTC/USD", Instant.parse("2026-12-07T12:00:00Z")), 7);

        assertThat(sent).containsEntry("BTC/USD", 2);
        ArgumentCaptor<MinuteBar> bars = ArgumentCaptor.forClass(MinuteBar.class);
        verify(publisher, times(2)).publishBackfilledBar(bars.capture());
        MinuteBar first = bars.getAllValues().getFirst();
        assertThat(first.symbol()).isEqualTo("BTC/USD");
        assertThat(first.time()).isEqualTo(Instant.parse("2026-12-07T12:01:00Z"));
        assertThat(first.tradeCount()).isEqualTo(3L);
        assertThat(meters.get("md.backfill.bars")
                        .tag("symbol", "BTC/USD")
                        .counter()
                        .count())
                .isEqualTo(2);
    }

    @Test
    void upToDateSymbolNeedsNoRequest() {
        Map<String, Integer> sent = backfill.backfill(Map.of("ETH/USD", Instant.parse("2026-12-07T12:09:00Z")), 7);

        assertThat(sent).containsEntry("ETH/USD", 0);
        verify(alpaca, never()).minuteBars(any(), any(), any());
    }

    @Test
    void longGapIsCappedAtTheBackfillLimit() {
        backfill.backfill(Map.of("SOL/USD", Instant.parse("2026-12-01T00:00:00Z")), 7);

        verify(alpaca)
                .minuteBars(
                        Symbol.parse("SOL/USD"),
                        Instant.parse("2026-12-06T12:09:00Z"),
                        Instant.parse("2026-12-07T12:09:00Z"));
    }

    @Test
    void stopsWhenTheLeadershipEnds() {
        given(alpaca.minuteBars(any(), any(), any()))
                .willReturn(List.of(bar("2026-12-07T12:01:00Z"), bar("2026-12-07T12:02:00Z")));
        given(leader.epoch()).willReturn(OptionalLong.of(7), OptionalLong.of(8));

        Map<String, Integer> sent = backfill.backfill(Map.of("BTC/USD", Instant.parse("2026-12-07T12:00:00Z")), 7);

        assertThat(sent).containsEntry("BTC/USD", 1);
    }

    @Test
    void symbolsWithoutARecordedTimeAreSkipped() {
        given(lastBarTimes.get("BTC/USD")).willReturn(Optional.of(Instant.parse("2026-12-07T12:00:00Z")));
        given(lastBarTimes.get("ETH/USD")).willReturn(Optional.empty());

        assertThat(backfill.lastBarTimes(Set.of(Symbol.parse("BTC/USD"), Symbol.parse("ETH/USD"))))
                .containsOnlyKeys("BTC/USD");
    }
}
