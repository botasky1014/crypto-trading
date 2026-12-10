package com.cryptotrading.order.service.impl;

import static org.assertj.core.api.Assertions.assertThat;

import com.cryptotrading.order.model.entity.Order;
import com.cryptotrading.order.model.enums.OrderSide;
import com.cryptotrading.order.model.enums.OrderSource;
import com.cryptotrading.order.model.enums.OrderType;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.math.BigDecimal;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** trade_fills_total / trade_volume_usd_total (P5-T11): labels, volume, and counting only committed fills. */
class OrderMetricsTest {

    final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    final OrderMetrics metrics = new OrderMetrics(meters);

    @AfterEach
    void clearSynchronization() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    static Order order(String symbol) {
        Order order = new Order();
        order.setSymbol(symbol);
        order.setSide(OrderSide.BUY);
        order.setType(OrderType.LIMIT);
        order.setSource(OrderSource.MANUAL);
        return order;
    }

    double fills() {
        return meters.get("trade.fills")
                .tags("symbol", "BTC/USD", "side", "BUY", "type", "LIMIT", "source", "MANUAL")
                .counter()
                .count();
    }

    @Test
    void aFillOutsideATransactionCountsAtOnceWithItsValue() {
        metrics.fill(order("BTC/USD"), new BigDecimal("0.002"), new BigDecimal("45000"));
        metrics.fill(order("BTC/USD"), new BigDecimal("0.001"), new BigDecimal("44000.5"));

        assertThat(fills()).isEqualTo(2.0);
        assertThat(meters.get("trade.volume.usd")
                        .tags("symbol", "BTC/USD", "side", "BUY", "type", "LIMIT", "source", "MANUAL")
                        .counter()
                        .count())
                .isEqualTo(134.0005);
    }

    @Test
    void aFillInATransactionCountsOnlyAfterTheCommit() {
        TransactionSynchronizationManager.initSynchronization();
        metrics.fill(order("BTC/USD"), new BigDecimal("0.002"), new BigDecimal("45000"));
        assertThat(meters.find("trade.fills").counter()).isNull();

        TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);
        assertThat(fills()).isEqualTo(1.0);
    }

    @Test
    void aRolledBackFillIsNotCounted() {
        TransactionSynchronizationManager.initSynchronization();
        metrics.fill(order("BTC/USD"), new BigDecimal("0.002"), new BigDecimal("45000"));

        TransactionSynchronizationManager.getSynchronizations()
                .forEach(sync -> sync.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK));
        assertThat(meters.find("trade.fills").counter()).isNull();
    }

    @Test
    void registeredLabelsStartAtZeroAndKeepCounting() {
        metrics.register(order("BTC/USD"));

        assertThat(fills()).isZero();
        assertThat(meters.get("trade.orders")
                        .tags("symbol", "BTC/USD", "side", "BUY", "type", "LIMIT", "source", "MANUAL")
                        .counter()
                        .count())
                .isZero();
        assertThat(meters.get("trade.volume.usd").counter().count()).isZero();

        metrics.fill(order("BTC/USD"), new BigDecimal("0.002"), new BigDecimal("45000"));
        assertThat(fills()).isEqualTo(1.0);
    }

    @Test
    void registeringAPairNotQuotedInUsdAddsNoVolume() {
        metrics.register(order("ETH/BTC"));

        assertThat(meters.find("trade.orders").tag("symbol", "ETH/BTC").counter())
                .isNotNull();
        assertThat(meters.find("trade.volume.usd").counter()).isNull();
    }

    @Test
    void pairsNotQuotedInUsdHaveNoVolume() {
        metrics.fill(order("ETH/BTC"), new BigDecimal("1"), new BigDecimal("0.05"));

        assertThat(meters.find("trade.fills").tag("symbol", "ETH/BTC").counter())
                .isNotNull();
        assertThat(meters.find("trade.volume.usd").counter()).isNull();
    }
}
