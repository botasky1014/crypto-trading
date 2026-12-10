package com.cryptotrading.order.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.cryptotrading.order.mapper.OrderMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The per-order counters of label sets already in the orders table exist at 0 once the service is ready. */
class OrderSeriesRegistrationTest {

    final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    final OrderMapper orders = mock(OrderMapper.class);
    final OrderSeriesRegistration registration = new OrderSeriesRegistration(orders, new OrderMetrics(meters));

    @Test
    void everyKnownLabelSetIsRegisteredAtZero() {
        when(orders.selectMetricLabels())
                .thenReturn(List.of(OrderMetricsTest.order("BTC/USD"), OrderMetricsTest.order("ETH/USD")));

        registration.registerSeenLabels();

        assertThat(meters.find("trade.orders").counters())
                .hasSize(2)
                .allSatisfy(c -> assertThat(c.count()).isZero());
        assertThat(meters.find("trade.fills").counters()).hasSize(2);
        assertThat(meters.find("trade.volume.usd").counters()).hasSize(2);
    }

    @Test
    void aDatabaseErrorDoesNotStopTheService() {
        when(orders.selectMetricLabels()).thenThrow(new IllegalStateException("database down"));

        assertThatCode(registration::registerSeenLabels).doesNotThrowAnyException();
        assertThat(meters.find("trade.orders").counters()).isEmpty();
    }
}
