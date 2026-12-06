package com.cryptotrading.marketdata.listener;

import com.cryptotrading.common.kafka.LeaderEpochFilter;
import com.cryptotrading.events.Topics;
import com.cryptotrading.events.marketdata.Bar;
import com.cryptotrading.marketdata.service.BarService;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/**
 * Stores bars (design.md 5.2.1, "stored"): {@code md.bars.1m} into {@code bar_1m}, {@code md.bars.agg} into {@code
 * bar_agg}. Consumer group {@value #GROUP}: across instances each bar is stored once. Minute bars of a former
 * leader (older {@code x-leader-epoch}) are dropped. Storing is an upsert, so a redelivery is harmless.
 */
@Component
public class BarListener {

    /** Without an explicit group, Spring Kafka would use the listener id as the group id. */
    static final String GROUP = "market-data-bar-store";

    private final BarService barService;

    public BarListener(BarService barService) {
        this.barService = barService;
    }

    @KafkaListener(
            id = "bar-store-1m",
            groupId = GROUP,
            topics = Topics.MD_BARS_1M,
            filter = LeaderEpochFilter.FOR_LISTENER)
    public void onMinuteBar(Bar bar) {
        barService.storeMinuteBar(bar);
    }

    /** Aggregated bars come from Kafka Streams on every instance, not from the leader: no epoch fencing. */
    @KafkaListener(id = "bar-store-agg", groupId = GROUP, topics = Topics.MD_BARS_AGG)
    public void onAggregatedBar(Bar bar) {
        barService.storeAggregatedBar(bar);
    }
}
