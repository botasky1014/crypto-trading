package com.cryptotrading.common.kafka;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.cryptotrading.common.kafka.idempotency.ConsumedEvents;
import com.cryptotrading.common.mybatis.consumed.ConsumedEventStore;
import com.cryptotrading.events.Topics;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationPredicate;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.kafka.autoconfigure.KafkaAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.kafka.listener.CommonErrorHandler;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.support.micrometer.KafkaRecordReceiverContext;
import org.springframework.kafka.support.micrometer.KafkaRecordSenderContext;

class CommonKafkaAutoConfigurationTest {

    final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(KafkaAutoConfiguration.class, CommonKafkaAutoConfiguration.class))
            .withPropertyValues("spring.kafka.bootstrap-servers=localhost:1");

    @Test
    void listenersGetTheRetryAndDeadLetterHandler() {
        runner.run(context -> {
            assertThat(context).hasSingleBean(DefaultErrorHandler.class).hasSingleBean(DeadLetterProducer.class);
            ConcurrentKafkaListenerContainerFactory<?, ?> factory =
                    context.getBean(ConcurrentKafkaListenerContainerFactory.class);
            assertThat(factory).extracting("commonErrorHandler").isSameAs(context.getBean(CommonErrorHandler.class));
        });
    }

    @Test
    void retrySettingsAreBound() {
        runner.withPropertyValues(
                        "crypto-trading.kafka.retry.max-attempts=5", "crypto-trading.kafka.retry.backoff=200ms")
                .run(context -> {
                    CommonKafkaProperties.Retry retry =
                            context.getBean(CommonKafkaProperties.class).retry();
                    assertThat(retry.maxAttempts()).isEqualTo(5);
                    assertThat(retry.backoff()).hasMillis(200);
                });
        runner.run(context -> {
            CommonKafkaProperties.Retry retry =
                    context.getBean(CommonKafkaProperties.class).retry();
            assertThat(retry.maxAttempts()).isEqualTo(3);
            assertThat(retry.backoff()).hasSeconds(1);
        });
    }

    @Test
    void epochFiltersAreHandedOutPerListenerAndNeverAppliedToAllListeners() {
        runner.run(context -> {
            LeaderEpochFilters filters = context.getBean(LeaderEpochFilters.class);
            assertThat(filters.newFilter()).isNotSameAs(filters.newFilter());
            // A RecordFilterStrategy bean would be set on Boot's default container factory (all listeners).
            assertThat(context.getBeanNamesForType(
                            org.springframework.kafka.listener.adapter.RecordFilterStrategy.class))
                    .isEmpty();
            assertThat(context.getBean(ConcurrentKafkaListenerContainerFactory.class))
                    .extracting("recordFilterStrategy")
                    .isNull();
        });
    }

    @Test
    void consumedEventsOnlyWithTheStore() {
        runner.run(context -> assertThat(context).doesNotHaveBean(ConsumedEvents.class));
        runner.withBean(ConsumedEventStore.class, () -> mock(ConsumedEventStore.class))
                .run(context -> assertThat(context).hasSingleBean(ConsumedEvents.class));
    }

    @Test
    void highFrequencyMarketDataIsNotObserved() {
        ObservationPredicate predicate = new CommonKafkaAutoConfiguration().untracedMarketDataTopics();

        assertThat(predicate.test("spring.kafka.template", sent(Topics.MD_QUOTES)))
                .isFalse();
        assertThat(predicate.test("spring.kafka.listener", received(Topics.MD_ORDERBOOK)))
                .isFalse();
        assertThat(predicate.test("spring.kafka.template", sent(Topics.MD_BARS_1M)))
                .isTrue();
        assertThat(predicate.test("spring.kafka.listener", received(Topics.ORDER_EVENTS)))
                .isTrue();
        assertThat(predicate.test("http.server.requests", new Observation.Context()))
                .isTrue();
    }

    private static KafkaRecordSenderContext sent(String topic) {
        return new KafkaRecordSenderContext(new ProducerRecord<>(topic, "k", "v"), "template", () -> "cluster");
    }

    private static KafkaRecordReceiverContext received(String topic) {
        return new KafkaRecordReceiverContext(
                new ConsumerRecord<>(topic, 0, 0L, "k", "v"), "listener", () -> "cluster");
    }
}
