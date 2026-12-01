package com.cryptotrading.alpaca.stream;

import static org.assertj.core.api.Assertions.assertThat;

import com.cryptotrading.alpaca.config.AlpacaProperties;
import java.time.Duration;
import org.junit.jupiter.api.Test;

class BackoffTest {

    @Test
    void doublesFromOneSecondUpToSixtyWithTwentyPercentJitter() {
        AlpacaProperties.Streams defaults = new AlpacaProperties().getStreams();
        long[] expected = {1_000, 2_000, 4_000, 8_000, 16_000, 32_000, 60_000, 60_000, 60_000};
        for (int failures = 1; failures <= expected.length; failures++) {
            long base = expected[failures - 1];
            for (int i = 0; i < 200; i++) {
                Duration delay = AlpacaStream.backoff(failures, defaults);
                assertThat(delay.toMillis()).as("attempt %d", failures).isBetween(base * 8 / 10, base * 12 / 10);
            }
        }
        assertThat(AlpacaStream.backoff(1_000, defaults).toMillis()).isBetween(48_000L, 72_000L);
    }
}
