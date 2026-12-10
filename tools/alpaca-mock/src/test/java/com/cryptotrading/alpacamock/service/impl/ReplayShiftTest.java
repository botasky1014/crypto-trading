package com.cryptotrading.alpacamock.service.impl;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import org.junit.jupiter.api.Test;

class ReplayShiftTest {

    private static final Duration BEHIND =
            Duration.ofMinutes(125).plusSeconds(17).plusMillis(400);

    @Test
    void alignedRunStartsLateSoThatShiftedTimesEqualTheClock() {
        ReplayServiceImpl.Shift shift = ReplayServiceImpl.Shift.of(BEHIND, true);

        assertThat(shift.shift()).isEqualTo(Duration.ofMinutes(126));
        assertThat(shift.delay()).isEqualTo(Duration.ofSeconds(42).plusMillis(600));
        // first + shift == now + delay: the first message goes out exactly at its shifted timestamp.
        assertThat(BEHIND.plus(shift.delay())).isEqualTo(shift.shift());
    }

    @Test
    void unalignedRunStartsAtOnceAndLagsTheClock() {
        ReplayServiceImpl.Shift shift = ReplayServiceImpl.Shift.of(BEHIND, false);

        assertThat(shift.shift()).isEqualTo(Duration.ofMinutes(125));
        assertThat(shift.delay()).isZero();
    }

    @Test
    void exactWholeMinutesNeedNoDelay() {
        ReplayServiceImpl.Shift shift = ReplayServiceImpl.Shift.of(Duration.ofMinutes(3), true);

        assertThat(shift.shift()).isEqualTo(Duration.ofMinutes(3));
        assertThat(shift.delay()).isZero();
    }
}
