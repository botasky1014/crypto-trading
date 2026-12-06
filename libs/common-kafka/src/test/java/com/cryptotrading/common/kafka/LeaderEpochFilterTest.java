package com.cryptotrading.common.kafka;

import static org.assertj.core.api.Assertions.assertThat;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.header.internals.RecordHeaders;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

class LeaderEpochFilterTest {

    final LeaderEpochFilter filter = new LeaderEpochFilter();

    static ConsumerRecord<Object, Object> record(String topic, @Nullable Long epoch) {
        ConsumerRecord<Object, Object> consumerRecord = new ConsumerRecord<>(topic, 0, 0L, "BTC/USD", "value");
        if (epoch != null) {
            EventHeaders.setLeaderEpoch(consumerRecord.headers(), epoch);
        }
        return consumerRecord;
    }

    @Test
    void olderEpochThanSeenIsDropped() {
        assertThat(filter.filter(record("md.trades", 5L))).isFalse();
        assertThat(filter.filter(record("md.trades", 5L))).isFalse();
        assertThat(filter.filter(record("md.trades", 6L))).isFalse();
        // A late message of the former leader.
        assertThat(filter.filter(record("md.trades", 5L))).isTrue();
        assertThat(filter.filter(record("md.trades", 6L))).isFalse();
        assertThat(filter.highestEpoch("md.trades")).hasValue(6);
    }

    @Test
    void topicsAreTrackedSeparatelyAndMessagesWithoutEpochAreKept() {
        filter.filter(record("md.trades", 9L));

        assertThat(filter.filter(record("md.quotes", 3L))).isFalse();
        assertThat(filter.filter(record("md.trades", null))).isFalse();
        assertThat(filter.isStale("md.trades", new RecordHeaders())).isFalse();
        assertThat(filter.highestEpoch("md.bars.1m")).isEmpty();
    }
}
