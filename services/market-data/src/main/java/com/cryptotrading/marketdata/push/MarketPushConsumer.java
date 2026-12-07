package com.cryptotrading.marketdata.push;

import com.cryptotrading.common.kafka.LeaderEpochFilter;
import com.cryptotrading.events.Topics;
import com.cryptotrading.events.marketdata.Bar;
import com.cryptotrading.events.marketdata.MarketTrade;
import com.cryptotrading.events.marketdata.OrderBookSnapshot;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/**
 * Market data for the browsers of this instance (design.md 5.2.5). Every instance reads all of it, so the consumer
 * group is new on every start ({@code market-data-push-<random>}) and starts at the end of the topics: a browser
 * wants the current value, not history. Messages of a former leader are dropped (epoch fencing per partition); the
 * aggregated bars carry no epoch and always pass.
 */
@Component
public class MarketPushConsumer {

    private static final Logger log = LoggerFactory.getLogger(MarketPushConsumer.class);

    static final String GROUP_EXPRESSION = "#{'market-data-push-' + T(java.util.UUID).randomUUID()}";

    /** Start of the latest bar per channel: a backfilled older bar must not replace the current one. */
    private final Map<String, Instant> latestBarStart = new ConcurrentHashMap<>();

    private final PushHub hub;
    private final PushFrames frames;
    private final TickerReferences references;

    public MarketPushConsumer(PushHub hub, PushFrames frames, TickerReferences references) {
        this.hub = hub;
        this.frames = frames;
        this.references = references;
    }

    @KafkaListener(
            id = "push",
            groupId = GROUP_EXPRESSION,
            topics = {Topics.MD_TRADES, Topics.MD_ORDERBOOK, Topics.MD_BARS_1M, Topics.MD_BARS_AGG},
            filter = LeaderEpochFilter.FOR_LISTENER,
            containerFactory = PushKafkaConfig.CONTAINER_FACTORY,
            properties = {"auto.offset.reset=latest"})
    public void onEvent(ConsumerRecord<String, Object> record) {
        switch (record.value()) {
            case MarketTrade trade -> {
                hub.publish(frames.ticker(trade, references.open24h(trade.getSymbol())));
                hub.publish(frames.trade(trade));
            }
            case OrderBookSnapshot book -> hub.publish(frames.book(book));
            case Bar bar -> onBar(bar);
            case null -> log.debug("Skipping an empty record on {}", record.topic());
            default ->
                log.debug("Not pushing a {} from {}", record.value().getClass().getName(), record.topic());
        }
    }

    private void onBar(Bar bar) {
        Frame frame = frames.bar(bar);
        Instant start = bar.getStartTime();
        Instant newest = latestBarStart.merge(frame.channel(), start, (a, b) -> a.isAfter(b) ? a : b);
        if (!start.isBefore(newest)) {
            hub.publish(frame);
        }
    }
}
