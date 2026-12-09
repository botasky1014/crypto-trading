package com.cryptotrading.strategy.listener;

import com.cryptotrading.common.kafka.LeaderEpochFilter;
import com.cryptotrading.events.Topics;
import com.cryptotrading.events.marketdata.Bar;
import com.cryptotrading.events.order.OrderEvent;
import com.cryptotrading.strategy.config.RuntimeKafkaConfig;
import com.cryptotrading.strategy.model.dto.BarData;
import com.cryptotrading.strategy.model.dto.OrderUpdate;
import com.cryptotrading.strategy.model.enums.BarTimeframe;
import com.cryptotrading.strategy.scheduler.Runners;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/**
 * Bars and order events for the instances running here (design.md 5.7.2, P7-T05). Every service instance reads all of
 * them, so the consumer group is new on every start ({@code strategy-runtime-<random>}) and starts at the end of the
 * topics: what an instance missed comes from market-data's bar history and, for orders, from order's state (P7-T08).
 * Minute bars of a former market-data leader are dropped (epoch fencing per partition); aggregated bars and order
 * events carry no epoch and always pass.
 */
@Component
public class StrategyEventsListener {

    private static final Logger log = LoggerFactory.getLogger(StrategyEventsListener.class);

    static final String GROUP_EXPRESSION = "#{'strategy-runtime-' + T(java.util.UUID).randomUUID()}";

    private final Runners runners;

    public StrategyEventsListener(Runners runners) {
        this.runners = runners;
    }

    @KafkaListener(
            id = "strategy-runtime",
            groupId = GROUP_EXPRESSION,
            topics = {Topics.MD_BARS_1M, Topics.MD_BARS_AGG, Topics.ORDER_EVENTS},
            filter = LeaderEpochFilter.FOR_LISTENER,
            containerFactory = RuntimeKafkaConfig.CONTAINER_FACTORY,
            properties = {"auto.offset.reset=latest"})
    public void onEvent(ConsumerRecord<String, Object> record) {
        switch (record.value()) {
            case Bar bar -> runners.dispatch(toBar(bar));
            case OrderEvent event -> runners.dispatch(toUpdate(event));
            case null -> log.debug("Skipping an empty record on {}", record.topic());
            default ->
                log.debug("Ignoring a {} from {}", record.value().getClass().getName(), record.topic());
        }
    }

    static BarData toBar(Bar bar) {
        return new BarData(
                bar.getSymbol(),
                BarTimeframe.fromEvent(bar.getTimeframe()),
                bar.getStartTime(),
                bar.getOpen(),
                bar.getHigh(),
                bar.getLow(),
                bar.getClose(),
                bar.getVolume());
    }

    static OrderUpdate toUpdate(OrderEvent event) {
        return new OrderUpdate(
                event.getEventType(),
                event.getOrderId(),
                event.getClientOrderId(),
                event.getUserId(),
                event.getSymbol(),
                event.getSide(),
                event.getType(),
                event.getSource(),
                event.getStatus(),
                event.getFilledQty(),
                event.getFillQty(),
                event.getFillPrice(),
                event.getOccurredAt(),
                event.getIdempotencyKey());
    }
}
