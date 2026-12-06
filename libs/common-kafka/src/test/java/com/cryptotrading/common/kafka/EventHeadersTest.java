package com.cryptotrading.common.kafka;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import org.apache.kafka.common.header.internals.RecordHeaders;
import org.junit.jupiter.api.Test;

class EventHeadersTest {

    @Test
    void leaderEpochIsReadableTextAndReplacesAnOlderValue() {
        RecordHeaders headers = new RecordHeaders();

        EventHeaders.setLeaderEpoch(headers, 7);
        EventHeaders.setLeaderEpoch(headers, 8);

        assertThat(headers.headers(EventHeaders.LEADER_EPOCH)).hasSize(1);
        assertThat(new String(headers.lastHeader("x-leader-epoch").value(), StandardCharsets.UTF_8))
                .isEqualTo("8");
        assertThat(EventHeaders.leaderEpoch(headers)).hasValue(8);
    }

    @Test
    void missingOrBrokenEpochIsEmpty() {
        RecordHeaders headers = new RecordHeaders();
        assertThat(EventHeaders.leaderEpoch(headers)).isEmpty();

        headers.add(EventHeaders.LEADER_EPOCH, "abc".getBytes(StandardCharsets.UTF_8));
        assertThat(EventHeaders.leaderEpoch(headers)).isEmpty();
    }

    @Test
    void backfillFlag() {
        RecordHeaders headers = new RecordHeaders();
        assertThat(EventHeaders.isBackfill(headers)).isFalse();

        EventHeaders.markBackfill(headers);

        assertThat(EventHeaders.isBackfill(headers)).isTrue();
        assertThat(headers.lastHeader("x-backfill").value())
                .asString(StandardCharsets.UTF_8)
                .isEqualTo("true");
    }

    @Test
    void traceParent() {
        RecordHeaders headers = new RecordHeaders();
        assertThat(EventHeaders.traceParent(headers)).isEmpty();

        String value = "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01";
        headers.add("traceparent", value.getBytes(StandardCharsets.UTF_8));

        assertThat(EventHeaders.traceParent(headers)).hasValue(value);
    }
}
