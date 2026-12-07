package com.cryptotrading.common.kafka.outbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.cryptotrading.events.EventClasses;
import com.cryptotrading.events.marketdata.MarketTrade;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class AvroPayloadsTest {

    @BeforeAll
    static void trust() {
        EventClasses.trust();
    }

    static MarketTrade trade() {
        return MarketTrade.newBuilder()
                .setEventId(UUID.randomUUID())
                .setOccurredAt(Instant.parse("2026-12-07T01:02:03.123456Z"))
                .setProducer("ledger")
                .setSymbol("BTC/USD")
                .setTime(Instant.parse("2026-12-07T01:02:03Z"))
                .setPrice(new BigDecimal("98765432109876543210.123456789012345678"))
                .setSize(new BigDecimal("0.000000000000000001"))
                .setTradeId(7L)
                .setTakerSide(null)
                .build();
    }

    @Test
    void eventRoundTripKeepsEveryDigit() {
        MarketTrade sent = trade();

        Object decoded = AvroPayloads.decode(MarketTrade.class.getName(), AvroPayloads.encode(sent));

        assertThat(decoded).isEqualTo(sent);
        assertThat(((MarketTrade) decoded).getPrice().toPlainString())
                .isEqualTo("98765432109876543210.123456789012345678");
    }

    @Test
    void onlyGeneratedEventClassesAreDecoded() {
        byte[] payload = AvroPayloads.encode(trade());

        assertThatThrownBy(() -> AvroPayloads.decode("java.lang.Runtime", payload))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Not an event class");
        assertThatThrownBy(() -> AvroPayloads.decode(EventClasses.class.getName(), payload))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Not an Avro record");
        assertThatThrownBy(() -> AvroPayloads.decode(EventClasses.PACKAGE + ".Missing", payload))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Unknown event class");
    }

    @Test
    void payloadOfAnotherSchemaIsRefused() {
        byte[] payload = AvroPayloads.encode(trade());
        payload[3] ^= 0x7f; // schema fingerprint

        assertThatThrownBy(() -> AvroPayloads.decode(MarketTrade.class.getName(), payload))
                .isInstanceOf(RuntimeException.class)
                .satisfies(e -> assertThat(e).isNotInstanceOf(IllegalArgumentException.class));
    }
}
