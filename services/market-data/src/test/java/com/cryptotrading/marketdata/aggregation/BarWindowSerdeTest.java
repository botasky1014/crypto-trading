package com.cryptotrading.marketdata.aggregation;

import static org.assertj.core.api.Assertions.assertThat;

import com.cryptotrading.events.marketdata.Bar;
import com.cryptotrading.events.marketdata.Timeframe;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class BarWindowSerdeTest {

    static Bar minute(Instant start, String close, String vwap, Long trades) {
        return Bar.newBuilder()
                .setEventId(UUID.randomUUID())
                .setOccurredAt(start)
                .setProducer("market-data")
                .setSymbol("BTC/USD")
                .setTimeframe(Timeframe.M1)
                .setStartTime(start)
                .setOpen(new BigDecimal("1.000000000000000001"))
                .setHigh(new BigDecimal("2"))
                .setLow(new BigDecimal("0.5"))
                .setClose(new BigDecimal(close))
                .setVolume(new BigDecimal("0.000000001"))
                .setVwap(vwap == null ? null : new BigDecimal(vwap))
                .setTradeCount(trades)
                .build();
    }

    @Test
    void roundTripKeepsEveryMinuteExactly() {
        BarWindow window = new BarWindow()
                .add(minute(Instant.parse("2026-12-07T10:01:00Z"), "1.5", null, null))
                .add(minute(Instant.parse("2026-12-07T10:00:00Z"), "1.25", "1.1", 4L));
        BarWindowSerde serde = new BarWindowSerde();

        BarWindow copy =
                serde.deserializer().deserialize("t", serde.serializer().serialize("t", window));

        assertThat(copy.minutes()).isEqualTo(window.minutes());
        assertThat(copy.minutes().firstEntry().getValue().open().toPlainString())
                .isEqualTo("1.000000000000000001");
        assertThat(serde.serializer().serialize("t", null)).isNull();
    }
}
