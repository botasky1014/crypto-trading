package com.cryptotrading.common.kafka;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.kafka.autoconfigure.KafkaProperties;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;

class KafkaDefaultsTest {

    private static KafkaProperties bind(Map<String, Object> settings) {
        StandardEnvironment environment = new StandardEnvironment();
        environment.getPropertySources().addFirst(new MapPropertySource("test", settings));
        new KafkaDefaults().postProcessEnvironment(environment, new SpringApplication());
        return Binder.get(environment).bindOrCreate("spring.kafka", KafkaProperties.class);
    }

    private static final Map<String, Object> SERVICE = Map.of(
            "spring.application.name", "market-data",
            "apicurio.registry.url", "http://localhost:8088/apis/registry/v3");

    @Test
    void producerIsIdempotentWithAvroValues() {
        Map<String, Object> producer = bind(SERVICE).buildProducerProperties();

        assertThat(producer)
                .containsEntry("acks", "all")
                .containsEntry("enable.idempotence", "true")
                .containsEntry("apicurio.registry.url", "http://localhost:8088/apis/registry/v3")
                .containsEntry("apicurio.registry.auto-register", "false")
                .containsEntry(
                        "apicurio.registry.artifact-resolver-strategy", DeadLetterAwareTopicIdStrategy.class.getName());
        assertThat(producer.get("value.serializer"))
                .hasToString("class io.apicurio.registry.serde.avro.AvroKafkaSerializer");
    }

    @Test
    void consumerReadsGeneratedClassesThroughTheErrorHandlingDeserializer() {
        Map<String, Object> consumer = bind(SERVICE).buildConsumerProperties();

        assertThat(consumer)
                .containsEntry("group.id", "market-data")
                .containsEntry("auto.offset.reset", "earliest")
                .containsEntry("apicurio.registry.use-specific-avro-reader", "true")
                .containsEntry(
                        "spring.deserializer.value.delegate.class",
                        "io.apicurio.registry.serde.avro.AvroKafkaDeserializer");
        assertThat(consumer.get("value.deserializer"))
                .hasToString("class org.springframework.kafka.support.serializer.ErrorHandlingDeserializer");
    }

    @Test
    void serviceSettingsWin() {
        KafkaProperties properties = bind(Map.of(
                "spring.application.name", "market-data",
                "apicurio.registry.url", "http://registry:8080/apis/registry/v3",
                "spring.kafka.consumer.group-id", "market-data-push-1",
                "spring.kafka.producer.acks", "1"));

        assertThat(properties.buildConsumerProperties()).containsEntry("group.id", "market-data-push-1");
        assertThat(properties.buildProducerProperties())
                .containsEntry("acks", "1")
                .containsEntry("apicurio.registry.url", "http://registry:8080/apis/registry/v3");
    }
}
