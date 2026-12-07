package com.cryptotrading.common.kafka.outbox;

import com.cryptotrading.events.EventClasses;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.apache.avro.Schema;
import org.apache.avro.message.BinaryMessageDecoder;
import org.apache.avro.message.BinaryMessageEncoder;
import org.apache.avro.specific.SpecificData;
import org.apache.avro.specific.SpecificRecord;

/**
 * Outbox payloads: Avro single-object encoding of a generated event class (schema fingerprint + binary data).
 * The fingerprint makes a payload written with a different schema version fail loudly instead of being misread;
 * such a message stays pending and shows up as stuck.
 */
final class AvroPayloads {

    private static final Map<String, Codec> CODECS = new ConcurrentHashMap<>();

    private AvroPayloads() {}

    private record Codec(BinaryMessageEncoder<SpecificRecord> encoder, BinaryMessageDecoder<SpecificRecord> decoder) {}

    static byte[] encode(SpecificRecord event) {
        try {
            ByteBuffer buffer = codec(event.getClass().getName()).encoder().encode(event);
            byte[] bytes = new byte[buffer.remaining()];
            buffer.get(bytes);
            return bytes;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static SpecificRecord decode(String type, byte[] payload) {
        try {
            return codec(type).decoder().decode(payload);
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot decode outbox payload of type " + type, e);
        }
    }

    private static Codec codec(String type) {
        return CODECS.computeIfAbsent(type, AvroPayloads::create);
    }

    private static Codec create(String type) {
        Class<?> eventClass = eventClass(type);
        // The generated class's own model knows its logical types (decimal amounts, timestamps).
        SpecificData model = SpecificData.getForClass(eventClass);
        Schema schema = model.getSchema(eventClass);
        return new Codec(new BinaryMessageEncoder<>(model, schema), new BinaryMessageDecoder<>(model, schema));
    }

    /** Only generated event classes: the type name comes from the database. */
    private static Class<?> eventClass(String type) {
        if (!type.startsWith(EventClasses.PACKAGE + ".")) {
            throw new IllegalArgumentException("Not an event class: " + type);
        }
        try {
            Class<?> eventClass = Class.forName(type, false, AvroPayloads.class.getClassLoader());
            if (!SpecificRecord.class.isAssignableFrom(eventClass)) {
                throw new IllegalArgumentException("Not an Avro record: " + type);
            }
            return eventClass;
        } catch (ClassNotFoundException e) {
            throw new IllegalArgumentException("Unknown event class: " + type, e);
        }
    }
}
