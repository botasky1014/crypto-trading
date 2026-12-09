package com.cryptotrading.strategy.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.kafka.autoconfigure.ConcurrentKafkaListenerContainerFactoryConfigurer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.FixedBackOff;

/**
 * Listener container of the runtime consumer (listener/StrategyEventsListener): like the default one, but a record
 * that fails is logged and skipped instead of being retried and sent to the dead letter topic. Every service instance
 * reads every record, so a dead letter would be written once per instance.
 */
@Configuration(proxyBeanMethods = false)
public class RuntimeKafkaConfig {

    public static final String CONTAINER_FACTORY = "runtimeListenerContainerFactory";

    private static final Logger log = LoggerFactory.getLogger(RuntimeKafkaConfig.class);

    @Bean(CONTAINER_FACTORY)
    ConcurrentKafkaListenerContainerFactory<Object, Object> runtimeListenerContainerFactory(
            ConcurrentKafkaListenerContainerFactoryConfigurer configurer, ConsumerFactory<Object, Object> consumers) {
        ConcurrentKafkaListenerContainerFactory<Object, Object> factory =
                new ConcurrentKafkaListenerContainerFactory<>();
        configurer.configure(factory, consumers);
        factory.setCommonErrorHandler(new DefaultErrorHandler(
                (consumerRecord, e) -> log.warn(
                        "Skipping {}-{}@{}: {}",
                        consumerRecord.topic(),
                        consumerRecord.partition(),
                        consumerRecord.offset(),
                        e.getMessage()),
                new FixedBackOff(0, 0)));
        return factory;
    }
}
