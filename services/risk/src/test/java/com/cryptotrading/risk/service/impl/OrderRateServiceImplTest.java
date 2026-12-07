package com.cryptotrading.risk.service.impl;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class OrderRateServiceImplTest {

    @Test
    void thePreviousMinuteCountsWithTheShareStillInsideTheWindow() {
        // Start of the minute: the whole previous minute is inside the window.
        assertThat(OrderRateServiceImpl.estimate(1, 30, 0)).isEqualTo(31);
        // Half way: half of the previous minute.
        assertThat(OrderRateServiceImpl.estimate(5, 30, 30_000)).isEqualTo(20);
        // End of the minute: only the current minute.
        assertThat(OrderRateServiceImpl.estimate(5, 30, 59_999)).isEqualTo(5);
    }
}
