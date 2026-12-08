package com.cryptotrading.events.testing;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.apache.avro.LogicalType;
import org.apache.avro.LogicalTypes;
import org.apache.avro.Schema;
import org.apache.avro.specific.SpecificRecordBase;
import org.jspecify.annotations.Nullable;

/**
 * The JSON view of an Avro event, as written in message contracts (P5-T10): field names as in the schema, decimals
 * as plain strings without trailing zeros ({@code "0.0004"}), timestamps as ISO-8601 ({@code Instant#toString}), UUIDs
 * as strings; null fields are left out. The view is lossless for the events' types, so a consumer can rebuild the
 * record from a contract's message and hand it to its listener.
 */
public final class EventJson {

    private EventJson() {}

    /** The record's fields in schema order, without the null ones. */
    public static Map<String, Object> toJson(SpecificRecordBase event) {
        Map<String, Object> json = new LinkedHashMap<>();
        for (Schema.Field field : event.getSchema().getFields()) {
            Object value = event.get(field.pos());
            if (value != null) {
                json.put(field.name(), toJsonValue(nonNull(field.schema()), value));
            }
        }
        return json;
    }

    /** Rebuilds a record from its JSON view; fields that are missing stay null. */
    public static <T extends SpecificRecordBase> T fromJson(Map<String, ?> json, Class<T> type) {
        T event;
        try {
            event = type.getDeclaredConstructor().newInstance();
        } catch (ReflectiveOperationException e) {
            throw new IllegalArgumentException("Cannot create " + type.getName(), e);
        }
        for (Schema.Field field : event.getSchema().getFields()) {
            Object value = json.get(field.name());
            event.put(field.pos(), value == null ? null : fromJsonValue(nonNull(field.schema()), value));
        }
        for (String name : json.keySet()) {
            if (event.getSchema().getField(name) == null) {
                throw new IllegalArgumentException(type.getSimpleName() + " has no field " + name);
            }
        }
        return event;
    }

    private static Object toJsonValue(Schema schema, Object value) {
        LogicalType logical = schema.getLogicalType();
        if (logical instanceof LogicalTypes.Decimal) {
            BigDecimal decimal = ((BigDecimal) value).stripTrailingZeros();
            return decimal.signum() == 0 ? "0" : decimal.toPlainString();
        }
        if (value instanceof Instant || value instanceof UUID || value instanceof CharSequence) {
            return value.toString();
        }
        return value;
    }

    private static Object fromJsonValue(Schema schema, Object value) {
        LogicalType logical = schema.getLogicalType();
        if (logical instanceof LogicalTypes.Decimal decimal) {
            return new BigDecimal(value.toString()).setScale(decimal.getScale());
        }
        if (logical instanceof LogicalTypes.TimestampMicros) {
            return Instant.parse(value.toString()).truncatedTo(ChronoUnit.MICROS);
        }
        if (logical instanceof LogicalTypes.TimestampMillis) {
            return Instant.parse(value.toString()).truncatedTo(ChronoUnit.MILLIS);
        }
        if (logical != null && "uuid".equals(logical.getName())) {
            return UUID.fromString(value.toString());
        }
        return switch (schema.getType()) {
            case LONG -> ((Number) value).longValue();
            case INT -> ((Number) value).intValue();
            case DOUBLE -> ((Number) value).doubleValue();
            case STRING, ENUM -> value.toString();
            default -> value;
        };
    }

    /** The non-null branch of an optional field ({@code ["null", T]}). */
    private static Schema nonNull(Schema schema) {
        if (schema.getType() != Schema.Type.UNION) {
            return schema;
        }
        @Nullable Schema found = null;
        for (Schema branch : schema.getTypes()) {
            if (branch.getType() != Schema.Type.NULL) {
                found = branch;
            }
        }
        if (found == null) {
            throw new IllegalArgumentException("Union without a value branch: " + schema);
        }
        return found;
    }
}
