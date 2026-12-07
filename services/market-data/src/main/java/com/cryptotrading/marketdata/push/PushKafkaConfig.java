package com.cryptotrading.marketdata.push;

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
 * Listener container of the push consumer: like the default one, but a record that fails is logged and skipped
 * instead of being retried and sent to the dead letter topic. Every instance reads every record, so a dead letter
 * would be written once per instance; the record is already dead-lettered by the storing consumer.
 */
@Configuration(proxyBeanMethods = false)
public class PushKafkaConfig {

    static final String CONTAINER_FACTORY = "pushListenerContainerFactory";

    private static final Logger log = LoggerFactory.getLogger(PushKafkaConfig.class);

    @Bean(CONTAINER_FACTORY)
    ConcurrentKafkaListenerContainerFactory<Object, Object> pushListenerContainerFactory(
            ConcurrentKafkaListenerContainerFactoryConfigurer configurer, ConsumerFactory<Object, Object> consumers) {
        ConcurrentKafkaListenerContainerFactory<Object, Object> factory =
                new ConcurrentKafkaListenerContainerFactory<>();
        configurer.configure(factory, consumers);
        factory.setCommonErrorHandler(new DefaultErrorHandler(
                (consumerRecord, e) -> log.warn(
                        "Not pushing {}-{}@{}: {}",
                        consumerRecord.topic(),
                        consumerRecord.partition(),
                        consumerRecord.offset(),
                        e.getMessage()),
                new FixedBackOff(0, 0)));
        return factory;
    }
}
