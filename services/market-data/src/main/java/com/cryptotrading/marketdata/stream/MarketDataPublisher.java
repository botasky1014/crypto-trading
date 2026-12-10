package com.cryptotrading.marketdata.stream;

import com.cryptotrading.alpaca.model.stream.MinuteBar;
import com.cryptotrading.alpaca.model.stream.QuoteTick;
import com.cryptotrading.alpaca.model.stream.TradeTick;
import com.cryptotrading.alpaca.stream.MarketDataListener;
import com.cryptotrading.common.kafka.EventHeaders;
import com.cryptotrading.common.leader.LeaderState;
import com.cryptotrading.common.observability.metrics.MarketMetrics;
import com.cryptotrading.events.Topics;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.util.OptionalLong;
import java.util.function.Supplier;
import org.apache.avro.specific.SpecificRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;

/**
 * Publishes the Leader's market data (design.md 5.2.1): trades to {@code md.trades}, quotes to {@code md.quotes},
 * minute bars to {@code md.bars.1m}, key = symbol, header {@code x-leader-epoch}; the last trade price goes to
 * Redis. Runs on the stream's thread: sending is asynchronous, failures are counted and logged, not retried
 * (market data is superseded within seconds; missing minute bars are backfilled, P3-T07).
 *
 * <p>Order books are handled by {@code orderbook/OrderBooks} (P3-T06).
 */
@Component
public class MarketDataPublisher implements MarketDataListener {

    private static final Logger log = LoggerFactory.getLogger(MarketDataPublisher.class);

    private final KafkaTemplate<String, Object> kafka;
    private final LeaderState leader;
    private final LastPriceWriter lastPrices;
    private final LastBarTimes lastBarTimes;
    private final MarketEventMapper mapper;
    private final MarketMetrics metrics;

    public MarketDataPublisher(
            KafkaTemplate<String, Object> kafka,
            LeaderState leader,
            LastPriceWriter lastPrices,
            LastBarTimes lastBarTimes,
            MeterRegistry meters,
            ObjectProvider<Clock> clock) {
        this.kafka = kafka;
        this.leader = leader;
        this.lastPrices = lastPrices;
        this.lastBarTimes = lastBarTimes;
        this.metrics = new MarketMetrics(meters);
        this.mapper = new MarketEventMapper(clock.getIfAvailable(Clock::systemUTC));
    }

    @Override
    public void onTrade(TradeTick trade) {
        if (publish(Topics.MD_TRADES, "trade", trade.symbol(), () -> mapper.trade(trade))) {
            lastPrices.record(trade.symbol(), trade.price(), trade.time());
        }
    }

    @Override
    public void onQuote(QuoteTick quote) {
        publish(Topics.MD_QUOTES, "quote", quote.symbol(), () -> mapper.quote(quote));
    }

    @Override
    public void onBar(MinuteBar bar) {
        if (publish(Topics.MD_BARS_1M, "bar", bar.symbol(), () -> mapper.minuteBar(bar), false)) {
            lastBarTimes.advance(bar.symbol(), bar.time());
        }
    }

    /**
     * Sends a minute bar fetched from the REST API to fill a gap (design.md 5.2.2), with header {@code
     * x-backfill=true}.
     *
     * @return whether it was sent (false when no longer leader)
     */
    public boolean publishBackfilledBar(MinuteBar bar) {
        boolean sent = publish(Topics.MD_BARS_1M, "backfill", bar.symbol(), () -> mapper.minuteBar(bar), true);
        if (sent) {
            lastBarTimes.advance(bar.symbol(), bar.time());
        }
        return sent;
    }

    private boolean publish(String topic, String type, String symbol, Supplier<SpecificRecord> event) {
        return publish(topic, type, symbol, event, false);
    }

    /** Sends the event if this instance is leader; returns whether it did. */
    private boolean publish(
            String topic, String type, String symbol, Supplier<SpecificRecord> event, boolean backfill) {
        OptionalLong epoch = leader.epoch();
        if (epoch.isEmpty()) {
            // The term ended while the stream was still delivering: a former leader must not send.
            return false;
        }
        metrics.message(type, symbol);
        ProducerRecord<String, Object> record = new ProducerRecord<>(topic, symbol, event.get());
        EventHeaders.setLeaderEpoch(record.headers(), epoch.getAsLong());
        if (backfill) {
            EventHeaders.markBackfill(record.headers());
        }
        try {
            var _ = kafka.send(record).whenComplete((result, error) -> {
                if (error != null) {
                    failed(topic, symbol, error);
                }
            });
        } catch (RuntimeException e) {
            // Serialization or a full buffer (max.block.ms) fail synchronously.
            failed(topic, symbol, e);
        }
        return true;
    }

    private void failed(String topic, String symbol, Throwable error) {
        metrics.publishFailed(topic);
        log.warn("Could not publish {} of {}: {}", topic, symbol, error.toString());
    }
}
