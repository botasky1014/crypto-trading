package com.cryptotrading.common.kafka;

import com.cryptotrading.common.kafka.idempotency.ConsumedEvents;
import com.cryptotrading.common.mybatis.consumed.ConsumedEventStore;
import com.cryptotrading.events.EventClasses;
import com.cryptotrading.events.Topics;
import io.micrometer.observation.ObservationPredicate;
import java.util.Set;
import org.apache.kafka.common.TopicPartition;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.kafka.autoconfigure.KafkaAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.core.ProducerFactory;
import org.springframework.kafka.listener.CommonErrorHandler;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.support.micrometer.KafkaRecordReceiverContext;
import org.springframework.kafka.support.micrometer.KafkaRecordSenderContext;
import org.springframework.util.backoff.FixedBackOff;

/**
 * Kafka conventions (design.md 6.2): trusted event classes, retry + dead letter topic for every listener of
 * Spring Boot's container factory, and the consumed_event helper. Client settings are in {@link
 * KafkaDefaults}.
 */
@AutoConfiguration(
        after = KafkaAutoConfiguration.class,
        afterName = "com.cryptotrading.common.mybatis.consumed.ConsumedEventAutoConfiguration")
@EnableConfigurationProperties(CommonKafkaProperties.class)
public class CommonKafkaAutoConfiguration {

    /** Topics whose messages are not observed (no span, no Kafka observation timer). */
    static final Set<String> UNTRACED_TOPICS = Set.of(Topics.MD_QUOTES, Topics.MD_TRADES, Topics.MD_ORDERBOOK);

    public CommonKafkaAutoConfiguration() {
        // The Apicurio deserializer creates the generated classes; Avro 1.12 refuses untrusted classes.
        EventClasses.trust();
    }

    /**
     * The high-frequency market data streams (quotes about 50/s, order book, trades) are not traced (P8-T02): every
     * message would be a trace of its own, sent and received by several consumers, and would bury the traces of
     * requests in Tempo. Bars stay traced: strategy signals start from them (design.md 9.5). Applies to the send
     * and the receive observation, so it also drops their spring_kafka_* timers, which no dashboard uses.
     */
    @Bean
    ObservationPredicate untracedMarketDataTopics() {
        return (name, context) -> switch (context) {
            case KafkaRecordSenderContext sender -> !UNTRACED_TOPICS.contains(sender.getDestination());
            case KafkaRecordReceiverContext receiver -> !UNTRACED_TOPICS.contains(receiver.getSource());
            default -> true;
        };
    }

    @Bean
    @ConditionalOnMissingBean
    DeadLetterProducer deadLetterProducer(ProducerFactory<?, ?> producerFactory) {
        return new DeadLetterProducer(producerFactory);
    }

    /**
     * Calls a failing listener {@code crypto-trading.kafka.retry.max-attempts} times, then sends the record
     * to {@code <topic>.DLT} (same partition) with Spring Kafka's exception headers. Records that cannot be
     * deserialized are not retried. Picked up by Spring Boot's listener container factory.
     */
    @Bean
    @ConditionalOnMissingBean(CommonErrorHandler.class)
    DefaultErrorHandler kafkaErrorHandler(DeadLetterProducer deadLetterProducer, CommonKafkaProperties properties) {
        DeadLetterPublishingRecoverer recoverer = new DeadLetterPublishingRecoverer(
                deadLetterProducer.template(),
                (record, exception) -> new TopicPartition(DeadLetterTopics.of(record.topic()), record.partition()));
        CommonKafkaProperties.Retry retry = properties.retry();
        FixedBackOff backOff = new FixedBackOff(retry.backoff().toMillis(), Math.max(0, retry.maxAttempts() - 1));
        return new DefaultErrorHandler(recoverer, backOff);
    }

    /**
     * Creates the fencing filters of the listeners: {@code @KafkaListener(filter = LeaderEpochFilter.FOR_LISTENER)}.
     * Not a {@code RecordFilterStrategy} bean itself, which Spring Boot would apply to every listener.
     */
    @Bean(LeaderEpochFilters.BEAN_NAME)
    @ConditionalOnMissingBean
    LeaderEpochFilters leaderEpochFilters() {
        return new LeaderEpochFilters();
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(ConsumedEventStore.class)
    static class ConsumedEventsConfiguration {

        @Bean
        @ConditionalOnBean(ConsumedEventStore.class)
        @ConditionalOnMissingBean
        ConsumedEvents consumedEvents(ConsumedEventStore store) {
            return new ConsumedEvents(store);
        }
    }
}
