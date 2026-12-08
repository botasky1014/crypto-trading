package com.cryptotrading.events.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.cryptotrading.events.EventClasses;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import org.apache.avro.AvroMissingFieldException;
import org.apache.avro.Schema;
import org.apache.avro.io.BinaryEncoder;
import org.apache.avro.io.DecoderFactory;
import org.apache.avro.io.EncoderFactory;
import org.apache.avro.specific.SpecificDatumReader;
import org.apache.avro.specific.SpecificDatumWriter;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** The audit record of design.md 5.9.2 plus the common event fields of design.md 6.2. */
class AuditEventSchemaTest {

    static final Schema SCHEMA = AuditEvent.getClassSchema();

    @BeforeAll
    static void trustEventClasses() {
        EventClasses.trust();
    }

    @Test
    void fieldsAreTheCommonFieldsFollowedByTheDesignRecord() {
        assertThat(SCHEMA.getFields())
                .extracting(Schema.Field::name)
                .containsExactly(
                        // design.md 6.2
                        "eventId",
                        "eventType",
                        "occurredAt",
                        "producer",
                        // design.md 5.9.2 (eventId and occurredAt are shared with the common fields)
                        "service",
                        "action",
                        "resourceType",
                        "resourceId",
                        "actorType",
                        "actorId",
                        "onBehalfOf",
                        "clientIp",
                        "userAgent",
                        "traceId",
                        "result",
                        "errorCode",
                        "before",
                        "after",
                        "reason");
        assertThat(SCHEMA.getField("eventType").defaultVal()).isEqualTo("AuditEvent");
    }

    @Test
    void onlyTheContextAndSnapshotFieldsAreOptional() {
        assertThat(SCHEMA.getFields().stream()
                        .filter(field -> field.schema().isNullable())
                        .map(Schema.Field::name))
                .containsExactly(
                        "onBehalfOf", "clientIp", "userAgent", "traceId", "errorCode", "before", "after", "reason");
        for (Schema.Field field : SCHEMA.getFields()) {
            if (field.schema().isNullable()) {
                // New optional fields must have a default to stay BACKWARD compatible; these already do.
                assertThat(field.hasDefaultValue()).as(field.name()).isTrue();
            }
        }
    }

    @Test
    void requiredFieldsCannotBeLeftOut() {
        assertThatThrownBy(() -> AuditEvent.newBuilder()
                        .setEventId(UUID.randomUUID())
                        .setOccurredAt(Instant.now())
                        .setProducer("order")
                        .build())
                .isInstanceOf(AvroMissingFieldException.class);
    }

    @Test
    void roundTripKeepsEveryField() throws IOException {
        AuditEvent event = AuditEvent.newBuilder()
                .setEventId(UUID.randomUUID())
                .setOccurredAt(Instant.now().truncatedTo(ChronoUnit.MICROS))
                .setProducer("order")
                .setService("order")
                .setAction("ORDER_CREATE")
                .setResourceType("ORDER")
                .setResourceId("42")
                .setActorType("SYSTEM")
                .setActorId("system:account-reset")
                .setOnBehalfOf("6f1c2d3e-0000-4000-8000-000000000001")
                .setClientIp("203.0.113.7")
                .setUserAgent("Mozilla/5.0")
                .setTraceId("4bf92f3577b34da6a3ce929d0e0e4736")
                .setResult("FAILURE")
                .setErrorCode("INSUFFICIENT_BALANCE")
                .setBefore("{\"status\":\"NEW\"}")
                .setAfter(null)
                .setReason("reset")
                .build();

        AuditEvent read = roundTrip(event);

        assertThat(read).isEqualTo(event);
        assertThat(read.getEventType()).isEqualTo("AuditEvent");
        assertThat(read.getAfter()).isNull();
    }

    @Test
    void minimalSuccessRecordLeavesTheOptionalFieldsNull() throws IOException {
        AuditEvent event = AuditEvent.newBuilder()
                .setEventId(UUID.randomUUID())
                .setOccurredAt(Instant.now().truncatedTo(ChronoUnit.MICROS))
                .setProducer("ledger")
                .setService("ledger")
                .setAction("BALANCE_INIT")
                .setResourceType("BALANCE")
                .setResourceId("0")
                .setActorType("SYSTEM")
                .setActorId("system:ledger-platform-init")
                .setResult("SUCCESS")
                .build();

        AuditEvent read = roundTrip(event);

        assertThat(read).isEqualTo(event);
        assertThat(List.of("onBehalfOf", "clientIp", "userAgent", "traceId", "errorCode", "before", "after", "reason"))
                .allSatisfy(name -> assertThat(read.get(name)).as(name).isNull());
    }

    private static AuditEvent roundTrip(AuditEvent event) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        BinaryEncoder encoder = EncoderFactory.get().binaryEncoder(out, null);
        new SpecificDatumWriter<>(AuditEvent.class).write(event, encoder);
        encoder.flush();
        return new SpecificDatumReader<>(AuditEvent.class)
                .read(null, DecoderFactory.get().binaryDecoder(out.toByteArray(), null));
    }
}
