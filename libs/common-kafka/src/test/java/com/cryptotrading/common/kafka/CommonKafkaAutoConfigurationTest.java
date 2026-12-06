package com.cryptotrading.common.kafka;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.cryptotrading.common.kafka.idempotency.ConsumedEvents;
import com.cryptotrading.common.mybatis.consumed.ConsumedEventStore;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.kafka.autoconfigure.KafkaAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.kafka.listener.CommonErrorHandler;
import org.springframework.kafka.listener.DefaultErrorHandler;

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
}
