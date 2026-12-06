package com.cryptotrading.marketdata.aggregation;

import com.cryptotrading.events.EventClasses;
import com.cryptotrading.events.marketdata.Bar;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import org.apache.avro.io.BinaryEncoder;
import org.apache.avro.io.DecoderFactory;
import org.apache.avro.io.EncoderFactory;
import org.apache.avro.specific.SpecificDatumReader;
import org.apache.avro.specific.SpecificDatumWriter;
import org.apache.kafka.common.serialization.Deserializer;
import org.apache.kafka.common.serialization.Serde;
import org.apache.kafka.common.serialization.Serializer;

/** Plain Avro binary serde for tests (no schema registry). */
final class AvroBarSerde implements Serde<Bar> {

    AvroBarSerde() {
        EventClasses.trust();
    }

    @Override
    public Serializer<Bar> serializer() {
        return (topic, bar) -> {
            try {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                BinaryEncoder encoder = EncoderFactory.get().binaryEncoder(out, null);
                new SpecificDatumWriter<>(Bar.class).write(bar, encoder);
                encoder.flush();
                return out.toByteArray();
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        };
    }

    @Override
    public Deserializer<Bar> deserializer() {
        return (topic, bytes) -> {
            try {
                return new SpecificDatumReader<>(Bar.class)
                        .read(null, DecoderFactory.get().binaryDecoder(bytes, null));
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        };
    }
}
