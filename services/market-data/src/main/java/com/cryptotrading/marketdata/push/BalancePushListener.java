package com.cryptotrading.marketdata.push;

import com.cryptotrading.events.Topics;
import com.cryptotrading.events.ledger.BalanceChanged;
import com.cryptotrading.marketdata.config.RedisKeys;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/**
 * Balance changes to the user's browsers (design.md 5.2.5, P4-T05): ledger.events → Redis {@code push:user:{userId}}
 * as {@code user:balances}, which {@link UserChannelRelay} forwards to the instance holding the user's connections.
 *
 * <p>One consumer group for all instances ({@value #GROUP}), so each change is published once; Redis fans it out.
 * The topic is keyed by user, so a user's changes keep their order. Starts at the end of the topic (a browser wants
 * the current balance, which it loads over REST when it connects); failures are logged and skipped (push only).
 * PLATFORM's balances are not pushed.
 */
@Component
public class BalancePushListener {

    private static final Logger log = LoggerFactory.getLogger(BalancePushListener.class);

    static final String GROUP = "market-data-balance-push";
    static final String PLATFORM_USER_ID = "0";

    private final StringRedisTemplate redis;
    private final PushFrames frames;

    public BalancePushListener(StringRedisTemplate redis, PushFrames frames) {
        this.redis = redis;
        this.frames = frames;
    }

    @KafkaListener(
            id = GROUP,
            groupId = GROUP,
            topics = Topics.LEDGER_EVENTS,
            containerFactory = PushKafkaConfig.CONTAINER_FACTORY,
            properties = {"auto.offset.reset=latest"})
    public void onEvent(ConsumerRecord<String, Object> record) {
        if (!(record.value() instanceof BalanceChanged event)) {
            log.debug("Not pushing a {} from {}", record.value(), record.topic());
            return;
        }
        if (PLATFORM_USER_ID.equals(event.getUserId())) {
            return;
        }
        redis.convertAndSend(RedisKeys.userChannel(event.getUserId()), frames.balance(event));
    }
}
