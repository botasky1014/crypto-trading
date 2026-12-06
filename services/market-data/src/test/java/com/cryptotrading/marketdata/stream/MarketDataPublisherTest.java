package com.cryptotrading.marketdata.stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.cryptotrading.alpaca.model.stream.MinuteBar;
import com.cryptotrading.alpaca.model.stream.QuoteTick;
import com.cryptotrading.alpaca.model.stream.TradeTick;
import com.cryptotrading.common.kafka.EventHeaders;
import com.cryptotrading.common.leader.LeaderState;
import com.cryptotrading.events.marketdata.Bar;
import com.cryptotrading.events.marketdata.MarketQuote;
import com.cryptotrading.events.marketdata.MarketTrade;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.OptionalLong;
import java.util.concurrent.CompletableFuture;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;

class MarketDataPublisherTest {

    static final Instant TIME = Instant.parse("2026-12-06T12:00:00Z");

    @SuppressWarnings("unchecked")
    final KafkaTemplate<String, Object> kafka = mock(KafkaTemplate.class);

    final LeaderState leader = mock(LeaderState.class);
    final LastPriceWriter lastPrices = mock(LastPriceWriter.class);
    final LastBarTimes lastBarTimes = mock(LastBarTimes.class);
    final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    MarketDataPublisher publisher;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        ObjectProvider<Clock> clock = mock(ObjectProvider.class);
        given(clock.getIfAvailable(any())).willReturn(Clock.systemUTC());
        publisher = new MarketDataPublisher(kafka, leader, lastPrices, lastBarTimes, meters, clock);
        given(kafka.send(any(ProducerRecord.class)))
                .willReturn(CompletableFuture.completedFuture(mock(SendResult.class)));
    }

    static TradeTick trade() {
        return new TradeTick("BTC/USD", TIME, new BigDecimal("45000.5"), new BigDecimal("0.01"), 7L, "B");
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    ProducerRecord<String, Object> sent() {
        ArgumentCaptor<ProducerRecord> record = ArgumentCaptor.forClass(ProducerRecord.class);
        verify(kafka).send(record.capture());
        return record.getValue();
    }

    @Test
    void notLeaderSendsNothing() {
        given(leader.epoch()).willReturn(OptionalLong.empty());

        publisher.onTrade(trade());
        publisher.onQuote(
                new QuoteTick("BTC/USD", TIME, BigDecimal.ONE, BigDecimal.ONE, BigDecimal.TWO, BigDecimal.ONE));

        verifyNoInteractions(kafka, lastPrices);
    }

    @Test
    void tradeGoesToItsTopicWithSymbolKeyAndEpochAndUpdatesTheLastPrice() {
        given(leader.epoch()).willReturn(OptionalLong.of(12));

        publisher.onTrade(trade());

        ProducerRecord<String, Object> record = sent();
        assertThat(record.topic()).isEqualTo("md.trades");
        assertThat(record.key()).isEqualTo("BTC/USD");
        assertThat(record.value()).isInstanceOf(MarketTrade.class);
        assertThat(EventHeaders.leaderEpoch(record.headers())).hasValue(12);
        verify(lastPrices).record("BTC/USD", new BigDecimal("45000.5"), TIME);
        assertThat(meters.get("md.messages")
                        .tags("type", "trade", "symbol", "BTC/USD")
                        .counter()
                        .count())
                .isEqualTo(1);
    }

    @Test
    void quoteAndBarTopics() {
        given(leader.epoch()).willReturn(OptionalLong.of(3));

        publisher.onQuote(
                new QuoteTick("ETH/USD", TIME, BigDecimal.ONE, BigDecimal.ONE, BigDecimal.TWO, BigDecimal.ONE));
        ProducerRecord<String, Object> quote = sent();
        assertThat(quote.topic()).isEqualTo("md.quotes");
        assertThat(quote.value()).isInstanceOf(MarketQuote.class);

        clearInvocations(kafka);
        publisher.onBar(new MinuteBar(
                "ETH/USD",
                TIME,
                BigDecimal.ONE,
                BigDecimal.ONE,
                BigDecimal.ONE,
                BigDecimal.ONE,
                BigDecimal.ONE,
                null,
                null));
        ProducerRecord<String, Object> bar = sent();
        assertThat(bar.topic()).isEqualTo("md.bars.1m");
        assertThat(bar.value()).isInstanceOf(Bar.class);
        assertThat(EventHeaders.isBackfill(bar.headers())).isFalse();
        verify(lastBarTimes).advance("ETH/USD", TIME);
        verify(lastPrices, never()).record(any(), any(), any());
    }

    @Test
    void backfilledBarIsMarkedAndAdvancesTheLastBarTime() {
        given(leader.epoch()).willReturn(OptionalLong.of(4));

        boolean sent = publisher.publishBackfilledBar(new MinuteBar(
                "BTC/USD",
                TIME,
                BigDecimal.ONE,
                BigDecimal.ONE,
                BigDecimal.ONE,
                BigDecimal.ONE,
                BigDecimal.ONE,
                3L,
                null));

        assertThat(sent).isTrue();
        ProducerRecord<String, Object> bar = sent();
        assertThat(bar.topic()).isEqualTo("md.bars.1m");
        assertThat(EventHeaders.isBackfill(bar.headers())).isTrue();
        assertThat(EventHeaders.leaderEpoch(bar.headers())).hasValue(4);
        verify(lastBarTimes).advance("BTC/USD", TIME);
    }

    @Test
    void backfillByAFormerLeaderIsNotSent() {
        given(leader.epoch()).willReturn(OptionalLong.empty());

        assertThat(publisher.publishBackfilledBar(new MinuteBar(
                        "BTC/USD",
                        TIME,
                        BigDecimal.ONE,
                        BigDecimal.ONE,
                        BigDecimal.ONE,
                        BigDecimal.ONE,
                        BigDecimal.ONE,
                        null,
                        null)))
                .isFalse();
        verifyNoInteractions(kafka, lastBarTimes);
    }

    @Test
    void failedSendIsCountedAndDoesNotThrow() {
        given(leader.epoch()).willReturn(OptionalLong.of(1));
        given(kafka.send(any(ProducerRecord.class)))
                .willReturn(CompletableFuture.failedFuture(new IllegalStateException("broker down")));

        publisher.onTrade(trade());

        assertThat(meters.get("md.publish.failed")
                        .tag("topic", "md.trades")
                        .counter()
                        .count())
                .isEqualTo(1);
    }

    @Test
    void synchronousFailureIsCountedToo() {
        given(leader.epoch()).willReturn(OptionalLong.of(1));
        given(kafka.send(any(ProducerRecord.class))).willThrow(new IllegalStateException("buffer full"));

        publisher.onTrade(trade());

        assertThat(meters.get("md.publish.failed")
                        .tag("topic", "md.trades")
                        .counter()
                        .count())
                .isEqualTo(1);
    }
}
