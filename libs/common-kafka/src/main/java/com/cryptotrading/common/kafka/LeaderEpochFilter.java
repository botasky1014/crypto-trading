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
 * the highest epoch already seen on its topic, i.e. a late message of a former leader. Messages without the
 * header are kept.
 *
 * <p>Registered as bean {@value #BEAN_NAME}: {@code @KafkaListener(topics = ..., filter = "leaderEpochFilter")}.
 * Stateful per instance; one bean can serve every listener, since the highest epoch is tracked per topic.
 */
public class LeaderEpochFilter implements RecordFilterStrategy<Object, Object> {

    public static final String BEAN_NAME = "leaderEpochFilter";

    private static final Logger log = LoggerFactory.getLogger(LeaderEpochFilter.class);

    private final ConcurrentMap<String, AtomicLong> highest = new ConcurrentHashMap<>();

    /** Whether a message of {@code topic} with these headers comes from an earlier leader term than seen before. */
    public boolean isStale(String topic, Headers headers) {
        OptionalLong epoch = EventHeaders.leaderEpoch(headers);
        if (epoch.isEmpty()) {
            return false;
        }
        long value = epoch.getAsLong();
        long seen = highest.computeIfAbsent(topic, key -> new AtomicLong(Long.MIN_VALUE))
                .accumulateAndGet(value, Math::max);
        return value < seen;
    }

    /** Returns {@code true} to discard the record (Spring Kafka's contract). */
    @Override
    public boolean filter(ConsumerRecord<Object, Object> consumerRecord) {
        boolean stale = isStale(consumerRecord.topic(), consumerRecord.headers());
        if (stale) {
            log.debug(
                    "Dropping {}-{}@{}: leader epoch {} is older than {}",
                    consumerRecord.topic(),
                    consumerRecord.partition(),
                    consumerRecord.offset(),
                    EventHeaders.leaderEpoch(consumerRecord.headers()),
                    highest.get(consumerRecord.topic()));
        }
        return stale;
    }

    /** Highest epoch seen on {@code topic}, empty when none. */
    public OptionalLong highestEpoch(String topic) {
        AtomicLong seen = highest.get(topic);
        return seen == null ? OptionalLong.empty() : OptionalLong.of(seen.get());
    }
}
