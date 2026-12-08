package com.cryptotrading.common.kafka.outbox;

import com.cryptotrading.common.mybatis.outbox.OutboxStore;
import com.cryptotrading.common.mybatis.outbox.OutboxWriter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.observation.ObservationRegistry;
import org.jspecify.annotations.Nullable;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.core.ProducerFactory;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Builds the publishing side ({@link EventOutbox}) and the delivery side ({@link OutboxDispatcher}) for an outbox
 * table. The service's {@code outbox} gets both from {@link OutboxKafkaAutoConfiguration}; a library with a table of
 * its own and the same structure (common-audit's {@code audit_outbox}, P6-T02) builds them here, so all tables share
 * the delivery rules, settings ({@code crypto-trading.outbox.*}), tracing and metrics (tagged with the table).
 */
public class OutboxFactory {

    private final PlatformTransactionManager transactionManager;
    private final ProducerFactory<?, ?> producerFactory;
    private final @Nullable ObservationRegistry observationRegistry;
    private final boolean observationEnabled;
    private final MeterRegistry meterRegistry;
    private final OutboxTracing tracing;
    private final OutboxProperties properties;

    OutboxFactory(
            PlatformTransactionManager transactionManager,
            ProducerFactory<?, ?> producerFactory,
            @Nullable ObservationRegistry observationRegistry,
            boolean observationEnabled,
            MeterRegistry meterRegistry,
            OutboxTracing tracing,
            OutboxProperties properties) {
        this.transactionManager = transactionManager;
        this.producerFactory = producerFactory;
        this.observationRegistry = observationRegistry;
        this.observationEnabled = observationEnabled;
        this.meterRegistry = meterRegistry;
        this.tracing = tracing;
        this.properties = properties;
    }

    /** Publishes events into the store's table in the current business transaction. */
    public EventOutbox eventOutbox(OutboxStore store) {
        return eventOutbox(new OutboxWriter(store));
    }

    EventOutbox eventOutbox(OutboxWriter writer) {
        return new EventOutbox(writer, tracing);
    }

    /**
     * Delivers the store's table. Register the result as a bean (it is a {@code SmartLifecycle}); it only starts
     * when the table exists.
     */
    public OutboxDispatcher dispatcher(OutboxStore store) {
        KafkaTemplate<String, Object> template =
                OutboxKafkaAutoConfiguration.outboxTemplate(producerFactory, properties);
        template.setObservationEnabled(observationEnabled);
        if (observationRegistry != null) {
            template.setObservationRegistry(observationRegistry);
        }
        OutboxMetrics metrics = new OutboxMetrics(meterRegistry, store.table());
        return new OutboxDispatcher(
                store, new TransactionTemplate(transactionManager), template, tracing, metrics, properties);
    }
}
