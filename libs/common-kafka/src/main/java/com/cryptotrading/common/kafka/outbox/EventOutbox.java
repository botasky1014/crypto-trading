package com.cryptotrading.common.kafka.outbox;

import com.cryptotrading.common.mybatis.outbox.OutboxMessage;
import com.cryptotrading.common.mybatis.outbox.OutboxWriter;
import java.util.LinkedHashMap;
import java.util.Map;
import org.apache.avro.specific.SpecificRecord;

/**
 * Publishes an event through the outbox (design.md 5.4.4, P4-T01): the event is stored in table {@code outbox} in
 * the current business transaction and delivered to Kafka by {@link OutboxDispatcher} after the commit. A rollback
 * removes it with the business change. Delivery is at least once: consumers deduplicate by {@code eventId}
 * ({@code ConsumedEvents}).
 *
 * <pre>{@code
 * @Transactional
 * public void allocate(...) {
 *     ... // conditional balance update, ledger entries
 *     eventOutbox.publish(Topics.LEDGER_EVENTS, Long.toString(userId), balanceChanged);
 * }
 * }</pre>
 *
 * <p>Events with the same topic and key are delivered in the order they were written. The current trace context
 * is stored with the event and becomes the parent of the delivery.
 */
public class EventOutbox {

    private final OutboxWriter writer;
    private final OutboxTracing tracing;

    EventOutbox(OutboxWriter writer, OutboxTracing tracing) {
        this.writer = writer;
        this.tracing = tracing;
    }

    /**
     * Stores the event for delivery.
     *
     * @throws IllegalStateException when called outside a transaction
     */
    public void publish(String topic, String key, SpecificRecord event) {
        publish(topic, key, event, Map.of());
    }

    /**
     * Stores the event for delivery with extra message headers (e.g. {@code EventHeaders.BACKFILL}); the trace
     * context is added unless {@code headers} already has it.
     *
     * @throws IllegalStateException when called outside a transaction
     */
    public void publish(String topic, String key, SpecificRecord event, Map<String, String> headers) {
        Map<String, String> all = new LinkedHashMap<>(tracing.currentContext());
        all.putAll(headers);
        writer.write(new OutboxMessage(topic, key, event.getClass().getName(), AvroPayloads.encode(event), all));
    }
}
