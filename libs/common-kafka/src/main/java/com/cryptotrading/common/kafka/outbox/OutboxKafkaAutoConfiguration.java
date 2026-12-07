package com.cryptotrading.common.kafka.outbox;

import com.cryptotrading.common.mybatis.outbox.OutboxStore;
import com.cryptotrading.common.mybatis.outbox.OutboxWriter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.observation.ObservationRegistry;
import java.util.Map;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingClass;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.kafka.autoconfigure.KafkaAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.core.ProducerFactory;
import org.springframework.kafka.support.ProducerListener;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Outbox delivery (P4-T01) for services with common-mybatis: {@link EventOutbox} to publish events in the business
 * transaction, {@link OutboxDispatcher} to deliver them. The dispatcher only starts when the service has the
 * {@code outbox} table (SQL in common-mybatis {@code db/fragments/outbox.sql}).
 */
@AutoConfiguration(
        after = KafkaAutoConfiguration.class,
        afterName = {
            "com.cryptotrading.common.mybatis.outbox.OutboxAutoConfiguration",
            "org.springframework.boot.jdbc.autoconfigure.DataSourceTransactionManagerAutoConfiguration"
        })
@ConditionalOnClass(name = "com.cryptotrading.common.mybatis.outbox.OutboxStore")
@ConditionalOnBean({OutboxStore.class, ProducerFactory.class, PlatformTransactionManager.class})
@EnableConfigurationProperties(OutboxProperties.class)
public class OutboxKafkaAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    EventOutbox eventOutbox(OutboxWriter writer, OutboxTracing outboxTracing) {
        return new EventOutbox(writer, outboxTracing);
    }

    @Bean
    @ConditionalOnMissingBean
    OutboxDispatcher outboxDispatcher(
            OutboxStore store,
            PlatformTransactionManager transactionManager,
            ProducerFactory<?, ?> producerFactory,
            ObjectProvider<ObservationRegistry> observationRegistry,
            ObjectProvider<MeterRegistry> meterRegistry,
            OutboxTracing outboxTracing,
            OutboxProperties properties,
            Environment environment) {
        KafkaTemplate<String, Object> template = outboxTemplate(producerFactory, properties);
        template.setObservationEnabled(
                environment.getProperty("spring.kafka.template.observation-enabled", Boolean.class, false));
        observationRegistry.ifAvailable(template::setObservationRegistry);
        OutboxMetrics metrics = new OutboxMetrics(meterRegistry.getIfAvailable(SimpleMeterRegistry::new));
        return new OutboxDispatcher(
                store, new TransactionTemplate(transactionManager), template, outboxTracing, metrics, properties);
    }

    /**
     * The service's producer settings with the send bounded by {@code send-timeout}: a missing topic or an
     * unreachable broker fails the attempt instead of blocking the batch (and its transaction) for minutes.
     */
    @SuppressWarnings("unchecked") // Spring Boot's factory serializes String keys and Avro values (KafkaDefaults)
    static KafkaTemplate<String, Object> outboxTemplate(
            ProducerFactory<?, ?> producerFactory, OutboxProperties properties) {
        long timeout = properties.sendTimeout().toMillis();
        Map<String, Object> overrides = Map.of(
                ProducerConfig.MAX_BLOCK_MS_CONFIG, timeout / 2,
                ProducerConfig.REQUEST_TIMEOUT_MS_CONFIG, (int) (timeout / 2),
                ProducerConfig.DELIVERY_TIMEOUT_MS_CONFIG, (int) timeout);
        KafkaTemplate<String, Object> template =
                new KafkaTemplate<>((ProducerFactory<String, Object>) producerFactory, overrides);
        // The dispatcher logs failures itself (without the payload); the default listener would log each at ERROR.
        template.setProducerListener(new ProducerListener<>() {});
        return template;
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "io.micrometer.tracing.Tracer")
    static class MicrometerTracingConfiguration {

        @Bean
        @ConditionalOnMissingBean
        OutboxTracing outboxTracing(
                ObjectProvider<io.micrometer.tracing.Tracer> tracer,
                ObjectProvider<io.micrometer.tracing.propagation.Propagator> propagator) {
            return new MicrometerOutboxTracing(tracer, propagator);
        }
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnMissingClass("io.micrometer.tracing.Tracer")
    static class NoTracingConfiguration {

        @Bean
        @ConditionalOnMissingBean
        OutboxTracing outboxTracing() {
            return OutboxTracing.NONE;
        }
    }
}
