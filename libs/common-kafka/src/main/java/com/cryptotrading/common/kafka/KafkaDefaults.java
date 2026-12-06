package com.cryptotrading.common.kafka;

import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.boot.EnvironmentPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;

/**
 * Default Kafka client settings of every service (design.md 6.2). Added with the lowest precedence, so
 * application.yml, Nacos, environment variables and command-line arguments win.
 *
 * <p>Addresses are not defaults: {@code spring.kafka.bootstrap-servers} and {@code apicurio.registry.url}
 * come from Nacos {@code common.yaml}.
 */
public class KafkaDefaults implements EnvironmentPostProcessor {

    static final String PROPERTY_SOURCE_NAME = "commonKafkaDefaults";

    static final Map<String, Object> DEFAULTS = defaults();

    private static Map<String, Object> defaults() {
        Map<String, Object> map = new LinkedHashMap<>();
        String producer = "spring.kafka.producer.";
        String consumer = "spring.kafka.consumer.";

        // Keys are plain strings (symbol, userId, ...); values are Avro through Apicurio.
        map.put(producer + "key-serializer", "org.apache.kafka.common.serialization.StringSerializer");
        map.put(producer + "value-serializer", "io.apicurio.registry.serde.avro.AvroKafkaSerializer");
        // Durable and without duplicates caused by producer retries.
        map.put(producer + "acks", "all");
        map.put(producer + "properties.enable.idempotence", "true");
        registry(map, producer);

        map.put(consumer + "key-deserializer", "org.apache.kafka.common.serialization.StringDeserializer");
        // A record that cannot be deserialized goes to the DLT instead of blocking the partition.
        map.put(
                consumer + "value-deserializer",
                "org.springframework.kafka.support.serializer.ErrorHandlingDeserializer");
        map.put(
                consumer + "properties.spring.deserializer.value.delegate.class",
                "io.apicurio.registry.serde.avro.AvroKafkaDeserializer");
        // Generated classes of libs/events-schema instead of GenericRecord.
        map.put(consumer + "properties.apicurio.registry.use-specific-avro-reader", "true");
        registry(map, consumer);
        // One consumer group per service by default; a module that needs its own group sets it on the listener.
        map.put(consumer + "group-id", "${spring.application.name}");
        // A new consumer group starts with what is still in the topic instead of skipping it.
        map.put(consumer + "auto-offset-reset", "earliest");

        // Trace context in message headers (traceparent) once tracing is on the classpath (P8).
        map.put("spring.kafka.template.observation-enabled", "true");
        map.put("spring.kafka.listener.observation-enabled", "true");
        return Map.copyOf(map);
    }

    /** Apicurio settings for the producer or the consumer (not the shared properties: AdminClient would warn). */
    private static void registry(Map<String, Object> map, String prefix) {
        String properties = prefix + "properties.apicurio.registry.";
        map.put(properties + "url", "${apicurio.registry.url}");
        // Artifact <topic>-value, and the source topic's artifact for <topic>.DLT.
        map.put(properties + "artifact-resolver-strategy", DeadLetterAwareTopicIdStrategy.class.getName());
        // Schemas are registered only by scripts/schema-register.sh, which also sets the BACKWARD rule.
        map.put(properties + "auto-register", "false");
        // JDK HttpClient (Vert.x is excluded, see build.gradle).
        map.put(properties + "http.adapter", "JDK");
    }

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        if (!environment.getPropertySources().contains(PROPERTY_SOURCE_NAME)) {
            environment.getPropertySources().addLast(new MapPropertySource(PROPERTY_SOURCE_NAME, DEFAULTS));
        }
    }
}
