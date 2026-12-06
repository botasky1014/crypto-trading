package com.cryptotrading.common.kafka;

import io.apicurio.registry.serde.avro.AvroKafkaSerializer;
import java.util.LinkedHashMap;
import java.util.Map;
import org.apache.avro.specific.SpecificRecord;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.apache.kafka.common.serialization.Serializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.core.ProducerFactory;
import org.springframework.kafka.support.serializer.DelegatingByTypeSerializer;

/**
 * Producer for dead letter topics. Same settings as the service's producer, but it accepts both kinds of
 * failed records: Avro events (the listener failed) and raw bytes (the value could not be deserialized,
 * so Spring Kafka sends the original bytes on).
 */
public class DeadLetterProducer implements DisposableBean {

    private final DefaultKafkaProducerFactory<Object, Object> producerFactory;
    private final KafkaTemplate<Object, Object> template;

    public DeadLetterProducer(ProducerFactory<?, ?> serviceProducerFactory) {
        Map<String, Object> config = new LinkedHashMap<>(serviceProducerFactory.getConfigurationProperties());
        this.producerFactory = new DefaultKafkaProducerFactory<>(config, keySerializer(), valueSerializer());
        this.template = new KafkaTemplate<>(producerFactory);
    }

    public KafkaTemplate<Object, Object> template() {
        return template;
    }

    @SuppressWarnings("unchecked") // the map is keyed by type; each serializer handles its own type
    private static Serializer<Object> keySerializer() {
        Map<Class<?>, Serializer<?>> byType = new LinkedHashMap<>();
        byType.put(byte[].class, new ByteArraySerializer());
        byType.put(String.class, new StringSerializer());
        return (Serializer<Object>) (Serializer<?>) new DelegatingByTypeSerializer(byType);
    }

    @SuppressWarnings("unchecked") // the map is keyed by type; each serializer handles its own type
    private static Serializer<Object> valueSerializer() {
        Map<Class<?>, Serializer<?>> byType = new LinkedHashMap<>();
        byType.put(byte[].class, new ByteArraySerializer());
        byType.put(SpecificRecord.class, new AvroKafkaSerializer<>());
        // assignable = true: generated event classes match SpecificRecord.
        return (Serializer<Object>) (Serializer<?>) new DelegatingByTypeSerializer(byType, true);
    }

    @Override
    public void destroy() {
        producerFactory.destroy();
    }
}
