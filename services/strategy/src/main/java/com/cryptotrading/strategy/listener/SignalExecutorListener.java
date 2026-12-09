package com.cryptotrading.strategy.listener;

import com.cryptotrading.events.Topics;
import com.cryptotrading.events.order.OrderEvent;
import com.cryptotrading.events.strategy.StrategySignal;
import com.cryptotrading.strategy.service.SignalExecutionService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/**
 * The order executor (design.md 5.7.2, P7-T09): one consumer group for all strategy instances, so each signal is
 * placed by one of them (failures are retried, then go to {@code strategy.signals.DLT}, common-kafka). A second group
 * keeps the signals' order status up to date from {@code order.events}.
 */
@Component
@ConditionalOnProperty(name = "strategy.executor.enabled", havingValue = "true", matchIfMissing = true)
public class SignalExecutorListener {

    private final SignalExecutionService executor;

    public SignalExecutorListener(SignalExecutionService executor) {
        this.executor = executor;
    }

    @KafkaListener(id = "strategy-executor", groupId = "strategy-executor", topics = Topics.STRATEGY_SIGNALS)
    public void onSignal(StrategySignal signal) {
        executor.execute(signal);
    }

    @KafkaListener(id = "strategy-signal-status", groupId = "strategy-signal-status", topics = Topics.ORDER_EVENTS)
    public void onOrderEvent(OrderEvent event) {
        executor.track(event);
    }
}
