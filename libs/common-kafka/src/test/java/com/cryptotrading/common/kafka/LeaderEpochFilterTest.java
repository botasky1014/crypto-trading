package com.cryptotrading.common.kafka;

import static org.assertj.core.api.Assertions.assertThat;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.header.internals.RecordHeaders;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

class LeaderEpochFilterTest {

    final LeaderEpochFilter filter = new LeaderEpochFilter();

    static ConsumerRecord<Object, Object> record(String topic, int partition, @Nullable Long epoch) {
        ConsumerRecord<Object, Object> consumerRecord = new ConsumerRecord<>(topic, partition, 0L, "BTC/USD", "value");
        if (epoch != null) {
            EventHeaders.setLeaderEpoch(consumerRecord.headers(), epoch);
        }
        return consumerRecord;
    }

    @Test
    void olderEpochThanSeenInThePartitionIsDropped() {
        assertThat(filter.filter(record("md.trades", 0, 5L))).isFalse();
        assertThat(filter.filter(record("md.trades", 0, 5L))).isFalse();
        assertThat(filter.filter(record("md.trades", 0, 6L))).isFalse();
        // A late message of the former leader.
        assertThat(filter.filter(record("md.trades", 0, 5L))).isTrue();
        assertThat(filter.filter(record("md.trades", 0, 6L))).isFalse();
        assertThat(filter.highestEpoch("md.trades", 0)).hasValue(6);
    }

    @Test
    void partitionsAreIndependent() {
        // Catching up: partition 1 already shows epoch 4 while partition 2 still has epoch 1 messages to read.
        assertThat(filter.filter(record("md.bars.1m", 1, 4L))).isFalse();
        assertThat(filter.filter(record("md.bars.1m", 2, 1L))).isFalse();
        assertThat(filter.filter(record("md.bars.1m", 2, 2L))).isFalse();
        assertThat(filter.filter(record("md.bars.1m", 2, 1L))).isTrue();
        assertThat(filter.highestEpoch("md.bars.1m", 1)).hasValue(4);
    }

    @Test
    void topicsAreTrackedSeparatelyAndMessagesWithoutEpochAreKept() {
        filter.filter(record("md.trades", 0, 9L));

        assertThat(filter.filter(record("md.quotes", 0, 3L))).isFalse();
        assertThat(filter.filter(record("md.trades", 0, null))).isFalse();
        assertThat(filter.isStale("md.trades", 0, new RecordHeaders())).isFalse();
        assertThat(filter.highestEpoch("md.bars.1m", 0)).isEmpty();
    }
}
