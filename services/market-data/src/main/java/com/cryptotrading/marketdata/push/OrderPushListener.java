package com.cryptotrading.marketdata.push;

import com.cryptotrading.events.Topics;
import com.cryptotrading.events.order.OrderEvent;
import com.cryptotrading.marketdata.config.RedisKeys;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/**
 * Order changes to the user's browsers (design.md 7.3, decided 2026-12-08, P5-T09): order.events → Redis {@code
 * push:user:{userId}} as {@code user:orders}, forwarded by {@link UserChannelRelay} like the balances.
 *
 * <p>Same rules as {@link BalancePushListener}: one consumer group for all instances ({@value #GROUP}), starts at the
 * end of the topic (the browser loads its orders over REST), failures are logged and skipped. order.events is keyed by
 * user, so a user's changes keep their order. Local rejections have no event; the browser sees them in the response to
 * its POST.
 */
@Component
public class OrderPushListener {

    private static final Logger log = LoggerFactory.getLogger(OrderPushListener.class);

    static final String GROUP = "market-data-order-push";

    private final StringRedisTemplate redis;
    private final PushFrames frames;

    public OrderPushListener(StringRedisTemplate redis, PushFrames frames) {
        this.redis = redis;
        this.frames = frames;
    }

    @KafkaListener(
            id = GROUP,
            groupId = GROUP,
            topics = Topics.ORDER_EVENTS,
            containerFactory = PushKafkaConfig.CONTAINER_FACTORY,
            properties = {"auto.offset.reset=latest"})
    public void onEvent(ConsumerRecord<String, Object> record) {
        if (!(record.value() instanceof OrderEvent event)) {
            log.debug("Not pushing a {} from {}", record.value(), record.topic());
            return;
        }
        redis.convertAndSend(RedisKeys.userChannel(event.getUserId()), frames.order(event));
    }
}
