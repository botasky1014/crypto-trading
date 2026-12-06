package com.cryptotrading.common.kafka;

import java.util.OptionalLong;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicLong;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.header.Headers;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.listener.adapter.RecordFilterStrategy;

/**
 * Fencing on the receiving side (design.md 5.2.2): drops a message whose {@code x-leader-epoch} is lower than
 * the highest epoch already seen <em>in the same partition</em>, i.e. a message a former leader appended after the
 * new leader had started. Messages without the header are kept.
 *
 * <p>Two rules make it correct:
 *
 * <ul>
 *   <li><b>Per partition:</b> Kafka orders messages only within a partition. A consumer catching up may read
 *       epoch 1 of one partition after epoch 4 of another; that message is old, not stale.
 *   <li><b>One instance per consumer:</b> two consumers of a partition (other groups, Kafka Streams) are at
 *       different positions; sharing the highest epoch would make the one behind drop valid messages. A listener
 *       gets its own instance with {@code @KafkaListener(filter = LeaderEpochFilter.FOR_LISTENER)} (the partitions
 *       of one listener container never overlap); Kafka Streams processors create one per task.
 * </ul>
 *
 * After a restart or a rebalance the first message of a partition is accepted.
 *
 * <p>Never register an instance as a bean: Spring Boot applies the context's {@code RecordFilterStrategy} bean to
 * every listener of its default container factory, all sharing that one instance.
 */
public class LeaderEpochFilter implements RecordFilterStrategy<Object, Object> {

    /** {@code @KafkaListener} filter expression: a new instance for the listener ({@link LeaderEpochFilters}). */
    public static final String FOR_LISTENER = "#{@" + LeaderEpochFilters.BEAN_NAME + ".newFilter()}";

    private static final Logger log = LoggerFactory.getLogger(LeaderEpochFilter.class);

    private final ConcurrentMap<String, AtomicLong> highest = new ConcurrentHashMap<>();

    private static String key(String topic, int partition) {
        return topic + "-" + partition;
    }

    /** Whether a message of this partition comes from an earlier leader term than one seen before in it. */
    public boolean isStale(String topic, int partition, Headers headers) {
        OptionalLong epoch = EventHeaders.leaderEpoch(headers);
        if (epoch.isEmpty()) {
            return false;
        }
        long value = epoch.getAsLong();
        long seen = highest.computeIfAbsent(key(topic, partition), k -> new AtomicLong(Long.MIN_VALUE))
                .accumulateAndGet(value, Math::max);
        return value < seen;
    }

    /** Returns {@code true} to discard the record (Spring Kafka's contract). */
    @Override
    public boolean filter(ConsumerRecord<Object, Object> consumerRecord) {
        boolean stale = isStale(consumerRecord.topic(), consumerRecord.partition(), consumerRecord.headers());
        if (stale) {
            log.debug(
                    "Dropping {}-{}@{}: leader epoch {} is older than {}",
                    consumerRecord.topic(),
                    consumerRecord.partition(),
                    consumerRecord.offset(),
                    EventHeaders.leaderEpoch(consumerRecord.headers()),
                    highestEpoch(consumerRecord.topic(), consumerRecord.partition()));
        }
        return stale;
    }

    /** Highest epoch seen in the partition, empty when none. */
    public OptionalLong highestEpoch(String topic, int partition) {
        AtomicLong seen = highest.get(key(topic, partition));
        return seen == null ? OptionalLong.empty() : OptionalLong.of(seen.get());
    }
}
