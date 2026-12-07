package com.cryptotrading.marketdata.push;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.cryptotrading.events.Topics;
import com.cryptotrading.events.ledger.BalanceChanged;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import tools.jackson.databind.json.JsonMapper;

class BalancePushListenerTest {

    static final Instant TIME = Instant.parse("2026-12-07T01:02:03.456789Z");

    final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    final PushFrames frames = new PushFrames(JsonMapper.builder().build());
    final BalancePushListener listener = new BalancePushListener(redis, frames);

    static BalanceChanged event(String userId, String available, String frozen) {
        return BalanceChanged.newBuilder()
                .setEventId(UUID.randomUUID())
                .setOccurredAt(TIME)
                .setProducer("ledger")
                .setUserId(userId)
                .setAsset("USD")
                .setAvailable(new BigDecimal(available).setScale(18))
                .setFrozen(new BigDecimal(frozen).setScale(18))
                .setAvailableDelta(new BigDecimal("1000").setScale(18))
                .setFrozenDelta(BigDecimal.ZERO.setScale(18))
                .setBalanceVersion(1)
                .setTxId(UUID.randomUUID())
                .setEntryType("ALLOCATE")
                .setRefType("PROVISION")
                .setRefId(userId)
                .build();
    }

    static ConsumerRecord<String, Object> record(Object value) {
        return new ConsumerRecord<>(Topics.LEDGER_EVENTS, 0, 0, "key", value);
    }

    @Test
    void balanceGoesToTheUsersChannelAsUserBalances() {
        listener.onEvent(record(event("u-1", "1000", "0")));

        verify(redis)
                .convertAndSend(
                        "push:user:u-1",
                        "{\"ch\":\"user:balances\",\"data\":{\"asset\":\"USD\",\"available\":\"1000\",\"frozen\":\"0\","
                                + "\"ts\":" + TIME.toEpochMilli() + "}}");
    }

    @Test
    void platformAndUnknownRecordsAreNotPushed() {
        listener.onEvent(record(event("0", "99000", "0")));
        listener.onEvent(record("something else"));

        verify(redis, never()).convertAndSend(anyString(), anyString());
    }

    @Test
    void amountsArePlainWithoutTrailingZeros() {
        assertThat(frames.balance(event("u-1", "512.30", "0.000000010")))
                .contains("\"available\":\"512.3\"", "\"frozen\":\"0.00000001\"");
    }
}
