package com.cryptotrading.events.marketdata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.cryptotrading.events.EventClasses;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.apache.avro.AvroTypeException;
import org.apache.avro.LogicalTypes;
import org.apache.avro.Schema;
import org.apache.avro.io.BinaryEncoder;
import org.apache.avro.io.DecoderFactory;
import org.apache.avro.io.EncoderFactory;
import org.apache.avro.specific.SpecificDatumReader;
import org.apache.avro.specific.SpecificDatumWriter;
import org.apache.avro.specific.SpecificRecord;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Conventions of design.md 6.2 checked on the generated classes, plus a binary round trip. */
class EventSchemaTest {

    static final List<Schema> SCHEMAS = List.of(
            MarketTrade.getClassSchema(),
            MarketQuote.getClassSchema(),
            OrderBookSnapshot.getClassSchema(),
            Bar.getClassSchema());

    @BeforeAll
    static void trustEventClasses() {
        EventClasses.trust();
    }

    @Test
    void everyEventHasTheCommonFields() {
        for (Schema schema : SCHEMAS) {
            assertThat(schema.getFields())
                    .extracting(Schema.Field::name)
                    .as(schema.getName())
                    .startsWith("eventId", "eventType", "occurredAt", "producer");
            assertThat(schema.getField("eventType").defaultVal()).isEqualTo(schema.getName());
        }
    }

    @Test
    void everyAmountIsDecimal38Scale18() {
        assertThat(decimalFields(MarketTrade.getClassSchema())).containsExactly("price", "size");
        assertThat(decimalFields(MarketQuote.getClassSchema()))
                .containsExactly("bidPrice", "bidSize", "askPrice", "askSize");
        assertThat(decimalFields(PriceLevel.getClassSchema())).containsExactly("price", "size");
        assertThat(decimalFields(Bar.getClassSchema()))
                .containsExactly("open", "high", "low", "close", "volume", "vwap");
    }

    private static List<String> decimalFields(Schema record) {
        return record.getFields().stream()
                .filter(field -> {
                    Schema type = field.schema().isNullable()
                            ? field.schema().getTypes().get(1)
                            : field.schema();
                    if (type.getLogicalType() instanceof LogicalTypes.Decimal decimal) {
                        assertThat(decimal.getPrecision()).as(field.name()).isEqualTo(38);
                        assertThat(decimal.getScale()).as(field.name()).isEqualTo(18);
                        return true;
                    }
                    return false;
                })
                .map(Schema.Field::name)
                .toList();
    }

    @Test
    void amountsKeepEveryDigitThroughBinaryEncoding() throws IOException {
        MarketTrade trade = trade(new BigDecimal("98765432109876543210.123456789012345678"));

        MarketTrade copy = roundTrip(trade, MarketTrade.class);

        assertThat(copy.getPrice()).isEqualByComparingTo("98765432109876543210.123456789012345678");
        // A value with fewer decimals comes back with scale 18 and the same value.
        assertThat(copy.getSize()).isEqualByComparingTo("0.5").hasScaleOf(18);
        assertThat(copy).isEqualTo(trade(copy.getPrice()));
    }

    @Test
    void moreThan18DecimalsIsRejectedInsteadOfRounded() {
        MarketTrade trade = trade(new BigDecimal("1.1234567890123456789"));

        assertThatThrownBy(() -> roundTrip(trade, MarketTrade.class)).hasRootCauseInstanceOf(AvroTypeException.class);
    }

    @Test
    void orderBookAndBarRoundTrip() throws IOException {
        OrderBookSnapshot book = OrderBookSnapshot.newBuilder()
                .setEventId(UUID.randomUUID())
                .setOccurredAt(Instant.parse("2026-12-06T12:00:00.123456Z"))
                .setProducer("market-data")
                .setSymbol("ETH/USD")
                .setTime(Instant.parse("2026-12-06T12:00:00.100Z"))
                .setBids(List.of(level("3000.1", "1.25"), level("3000", "2")))
                .setAsks(List.of(level("3000.2", "0.000000000000000001")))
                .build();
        Bar bar = Bar.newBuilder()
                .setEventId(UUID.randomUUID())
                .setOccurredAt(Instant.parse("2026-12-06T12:01:00.000001Z"))
                .setProducer("market-data")
                .setSymbol("BTC/USD")
                .setTimeframe(Timeframe.M1)
                .setStartTime(Instant.parse("2026-12-06T12:00:00Z"))
                .setOpen(new BigDecimal("1"))
                .setHigh(new BigDecimal("2"))
                .setLow(new BigDecimal("0.5"))
                .setClose(new BigDecimal("1.5"))
                .setVolume(new BigDecimal("10"))
                .build();

        OrderBookSnapshot bookCopy = roundTrip(book, OrderBookSnapshot.class);
        Bar barCopy = roundTrip(bar, Bar.class);

        assertThat(bookCopy.getEventType()).isEqualTo("OrderBookSnapshot");
        assertThat(bookCopy.getOccurredAt()).isEqualTo(book.getOccurredAt());
        assertThat(bookCopy.getAsks().getFirst().getSize()).isEqualByComparingTo("0.000000000000000001");
        assertThat(bookCopy.getBids())
                .extracting(PriceLevel::getPrice)
                .map(BigDecimal::toPlainString)
                .containsExactly("3000.100000000000000000", "3000.000000000000000000");
        assertThat(barCopy.getVwap()).isNull();
        assertThat(barCopy.getTradeCount()).isNull();
        assertThat(barCopy.getTimeframe()).isEqualTo(Timeframe.M1);
    }

    private static PriceLevel level(String price, String size) {
        return new PriceLevel(new BigDecimal(price), new BigDecimal(size));
    }

    private static MarketTrade trade(BigDecimal price) {
        return MarketTrade.newBuilder()
                .setEventId(UUID.fromString("6b1f3d0e-2c4a-4f8e-9d7b-1a2b3c4d5e6f"))
                .setOccurredAt(Instant.parse("2026-12-06T12:00:00.000001Z"))
                .setProducer("market-data")
                .setSymbol("BTC/USD")
                .setTime(Instant.parse("2026-12-06T11:59:59.999999Z"))
                .setPrice(price)
                .setSize(new BigDecimal("0.500000000000000000"))
                .setTradeId(42L)
                .setTakerSide(TakerSide.BUY)
                .build();
    }

    private static <T extends SpecificRecord> T roundTrip(T event, Class<T> type) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        BinaryEncoder encoder = EncoderFactory.get().binaryEncoder(out, null);
        new SpecificDatumWriter<T>(event.getSchema()).write(event, encoder);
        encoder.flush();
        return new SpecificDatumReader<>(type).read(null, DecoderFactory.get().binaryDecoder(out.toByteArray(), null));
    }
}
