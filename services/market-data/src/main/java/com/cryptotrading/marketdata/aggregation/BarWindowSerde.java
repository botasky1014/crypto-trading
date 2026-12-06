package com.cryptotrading.marketdata.aggregation;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.util.Map;
import java.util.TreeMap;
import org.apache.kafka.common.serialization.Deserializer;
import org.apache.kafka.common.serialization.Serde;
import org.apache.kafka.common.serialization.Serializer;

/**
 * Binary format of {@link BarWindow} for the window stores and their changelog topics. Internal state, so it does
 * not go through the schema registry (with auto-registration off, a registry serde would fail on the changelog
 * topics). Decimals are written as plain strings: exact, and small for these values.
 */
public final class BarWindowSerde implements Serde<BarWindow> {

    private static final int VERSION = 1;

    @Override
    public Serializer<BarWindow> serializer() {
        return (topic, window) -> window == null ? null : write(window);
    }

    @Override
    public Deserializer<BarWindow> deserializer() {
        return (topic, bytes) -> bytes == null ? null : read(bytes);
    }

    static byte[] write(BarWindow window) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            out.writeByte(VERSION);
            out.writeInt(window.minutes().size());
            for (Map.Entry<Long, BarWindow.Minute> entry : window.minutes().entrySet()) {
                BarWindow.Minute minute = entry.getValue();
                out.writeLong(entry.getKey());
                writeDecimal(out, minute.open());
                writeDecimal(out, minute.high());
                writeDecimal(out, minute.low());
                writeDecimal(out, minute.close());
                writeDecimal(out, minute.volume());
                out.writeBoolean(minute.vwap() != null);
                if (minute.vwap() != null) {
                    writeDecimal(out, minute.vwap());
                }
                out.writeBoolean(minute.tradeCount() != null);
                if (minute.tradeCount() != null) {
                    out.writeLong(minute.tradeCount());
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return bytes.toByteArray();
    }

    static BarWindow read(byte[] bytes) {
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(bytes))) {
            int version = in.readByte();
            if (version != VERSION) {
                throw new IllegalStateException("Unknown bar window format " + version);
            }
            int count = in.readInt();
            TreeMap<Long, BarWindow.Minute> minutes = new TreeMap<>();
            for (int i = 0; i < count; i++) {
                long start = in.readLong();
                BigDecimal open = readDecimal(in);
                BigDecimal high = readDecimal(in);
                BigDecimal low = readDecimal(in);
                BigDecimal close = readDecimal(in);
                BigDecimal volume = readDecimal(in);
                BigDecimal vwap = in.readBoolean() ? readDecimal(in) : null;
                Long tradeCount = in.readBoolean() ? in.readLong() : null;
                minutes.put(start, new BarWindow.Minute(open, high, low, close, volume, vwap, tradeCount));
            }
            return new BarWindow(minutes);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static void writeDecimal(DataOutputStream out, BigDecimal value) throws IOException {
        out.writeUTF(value.toPlainString());
    }

    private static BigDecimal readDecimal(DataInputStream in) throws IOException {
        return new BigDecimal(in.readUTF());
    }
}
