package com.cryptotrading.marketdata.aggregation;

import com.cryptotrading.common.kafka.EventHeaders;
import com.cryptotrading.common.kafka.LeaderEpochFilter;
import com.cryptotrading.events.Topics;
import com.cryptotrading.events.marketdata.Bar;
import com.cryptotrading.events.marketdata.Timeframe;
import com.cryptotrading.marketdata.model.enums.BarTimeframe;
import java.time.Clock;
import java.time.Duration;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.header.internals.RecordHeaders;
import org.apache.kafka.common.serialization.Serde;
import org.apache.kafka.common.serialization.Serdes;
import org.apache.kafka.streams.KeyValue;
import org.apache.kafka.streams.StreamsBuilder;
import org.apache.kafka.streams.kstream.Consumed;
import org.apache.kafka.streams.kstream.Grouped;
import org.apache.kafka.streams.kstream.KStream;
import org.apache.kafka.streams.kstream.Materialized;
import org.apache.kafka.streams.kstream.Produced;
import org.apache.kafka.streams.kstream.TimeWindows;
import org.apache.kafka.streams.processor.TimestampExtractor;
import org.apache.kafka.streams.processor.api.FixedKeyProcessor;
import org.apache.kafka.streams.processor.api.FixedKeyProcessorContext;
import org.apache.kafka.streams.processor.api.FixedKeyRecord;
import org.apache.kafka.streams.state.Stores;
import org.jspecify.annotations.Nullable;

/**
 * Kafka Streams: minute bars ({@code md.bars.1m}) → 5m / 15m / 1h bars ({@code md.bars.agg}, design.md 5.2.1).
 *
 * <ul>
 *   <li>Event time is the bar's start, so windows are aligned to UTC (like {@code time_bucket}) and backfilled
 *       minutes land in their window.
 *   <li>Every change of a window is sent (the current 5m bar is updated each minute); windows accept minutes up
 *       to {@code grace} after they end (backfill after an outage, see {@link #graceFor(Duration)}).
 *   <li>Minute bars of a former leader (older {@code x-leader-epoch}) are dropped.
 *   <li>Window stores are in memory (no RocksDB native memory) with changelog topics for restore.
 *   <li>The aggregated bars carry no {@code x-leader-epoch} / {@code x-backfill} headers: Kafka Streams would copy
 *       them from the minute bar that triggered the update, and an old minute re-processed after a reset would then
 *       look like a message of a former leader.
 * </ul>
 *
 * The key stays the symbol, so there is no repartition topic.
 */
public final class BarAggregationTopology {

    static final String PRODUCER = "market-data";
    static final List<BarTimeframe> TIMEFRAMES = List.of(BarTimeframe.M5, BarTimeframe.M15, BarTimeframe.H1);

    private BarAggregationTopology() {}

    /**
     * Grace period for a backfill limit: every minute the backfill may send (up to {@code backfillMax} old) is still
     * aggregated, whatever arrived before it. Kafka Streams drops a minute once its window ended {@code grace} before
     * the partition's stream time, and that time is moved by every record of the partition: a live bar, or the
     * backfill of another symbol on the same partition (symbols are backfilled one after the other). So the grace
     * covers the backfill limit plus the largest window.
     */
    public static Duration graceFor(Duration backfillMax) {
        Duration largest = TIMEFRAMES.stream()
                .map(BarTimeframe::length)
                .max(Duration::compareTo)
                .orElseThrow();
        return backfillMax.plus(largest);
    }

    /** Name of the window store (and of its changelog topic suffix) of a timeframe. */
    static String storeName(BarTimeframe timeframe) {
        return "bar-window-" + timeframe.code();
    }

    public static KStream<String, Bar> build(StreamsBuilder builder, Serde<Bar> barSerde, Duration grace, Clock clock) {
        KStream<String, Bar> minutes = builder.stream(
                        Topics.MD_BARS_1M,
                        Consumed.with(Serdes.String(), barSerde).withTimestampExtractor(new BarStartExtractor()))
                // A new filter per task (= partition): see LeaderEpochFilter.
                .processValues(() -> new EpochFilter(new LeaderEpochFilter()))
                .filter((symbol, bar) -> symbol != null && bar != null && bar.getTimeframe() == Timeframe.M1);
        for (BarTimeframe timeframe : TIMEFRAMES) {
            Duration size = timeframe.length();
            minutes.groupByKey(Grouped.with(Serdes.String(), barSerde))
                    .windowedBy(TimeWindows.ofSizeAndGrace(size, grace))
                    .aggregate(
                            BarWindow::new,
                            (symbol, bar, window) -> window.add(bar),
                            Materialized.<String, BarWindow>as(Stores.inMemoryWindowStore(
                                            storeName(timeframe), size.plus(grace), size, false))
                                    .withKeySerde(Serdes.String())
                                    .withValueSerde(new BarWindowSerde()))
                    .toStream()
                    .filter((window, state) -> state != null)
                    .map((window, state) -> KeyValue.pair(
                            window.key(),
                            state.toBar(
                                    window.key(),
                                    timeframe.event(),
                                    window.window().startTime(),
                                    clock.instant().truncatedTo(ChronoUnit.MICROS),
                                    PRODUCER)))
                    // Kafka Streams copies the headers of the triggering minute bar; the aggregates are not sent
                    // by the leader, so its epoch (and backfill flag) must not travel with them.
                    .processValues(WithoutLeaderHeaders::new)
                    .to(Topics.MD_BARS_AGG, Produced.with(Serdes.String(), barSerde));
        }
        return minutes;
    }

    /** Event time = start of the bar. */
    static final class BarStartExtractor implements TimestampExtractor {

        @Override
        public long extract(ConsumerRecord<Object, Object> consumerRecord, long partitionTime) {
            return consumerRecord.value() instanceof Bar bar
                    ? bar.getStartTime().toEpochMilli()
                    : consumerRecord.timestamp();
        }
    }

    /** Removes the leader's headers that Kafka Streams copied from the input. */
    static final class WithoutLeaderHeaders implements FixedKeyProcessor<String, Bar, Bar> {

        private @Nullable FixedKeyProcessorContext<String, Bar> context;

        @Override
        public void init(FixedKeyProcessorContext<String, Bar> context) {
            this.context = context;
        }

        @Override
        public void process(FixedKeyRecord<String, Bar> fixedKeyRecord) {
            RecordHeaders headers = new RecordHeaders(fixedKeyRecord.headers().toArray());
            headers.remove(EventHeaders.LEADER_EPOCH);
            headers.remove(EventHeaders.BACKFILL);
            Objects.requireNonNull(context, "init() not called").forward(fixedKeyRecord.withHeaders(headers));
        }
    }

    /** Drops minute bars of a former leader (fencing, design.md 5.2.2). */
    static final class EpochFilter implements FixedKeyProcessor<String, Bar, Bar> {

        private final LeaderEpochFilter epochs;
        // Set by init() before the first process() call.
        private @Nullable FixedKeyProcessorContext<String, Bar> context;

        EpochFilter(LeaderEpochFilter epochs) {
            this.epochs = epochs;
        }

        @Override
        public void init(FixedKeyProcessorContext<String, Bar> context) {
            this.context = context;
        }

        @Override
        public void process(FixedKeyRecord<String, Bar> fixedKeyRecord) {
            FixedKeyProcessorContext<String, Bar> current = Objects.requireNonNull(context, "init() not called");
            int partition = current.recordMetadata()
                    .map(metadata -> metadata.partition())
                    .orElse(-1);
            if (!epochs.isStale(Topics.MD_BARS_1M, partition, fixedKeyRecord.headers())) {
                current.forward(fixedKeyRecord);
            }
        }
    }
}
