package com.cryptotrading.common.kafka.outbox;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import org.junit.jupiter.api.Test;

class OutboxPropertiesTest {

    final OutboxProperties properties = new OutboxProperties(
            true,
            Duration.ofMillis(200),
            100,
            Duration.ofSeconds(10),
            Duration.ofSeconds(1),
            Duration.ofMinutes(5),
            10,
            Duration.ofDays(3),
            Duration.ofHours(1),
            Duration.ofSeconds(15));

    @Test
    void backoffDoublesUpToTheMaximum() {
        assertThat(properties.backoff(1)).isEqualTo(Duration.ofSeconds(1));
        assertThat(properties.backoff(2)).isEqualTo(Duration.ofSeconds(2));
        assertThat(properties.backoff(5)).isEqualTo(Duration.ofSeconds(16));
        assertThat(properties.backoff(9)).isEqualTo(Duration.ofMinutes(4).plusSeconds(16));
        assertThat(properties.backoff(10)).isEqualTo(Duration.ofMinutes(5));
        assertThat(properties.backoff(1000)).isEqualTo(Duration.ofMinutes(5));
    }
}
