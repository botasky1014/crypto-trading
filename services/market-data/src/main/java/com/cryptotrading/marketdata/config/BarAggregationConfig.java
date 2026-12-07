package com.cryptotrading.marketdata.config;

import com.cryptotrading.common.kafka.DeadLetterAwareTopicIdStrategy;
import com.cryptotrading.events.marketdata.Bar;
import com.cryptotrading.marketdata.aggregation.BarAggregationTopology;
import io.apicurio.registry.serde.avro.AvroSerde;
import java.time.Clock;
import java.util.Map;
import org.apache.kafka.streams.StreamsBuilder;
import org.apache.kafka.streams.kstream.KStream;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.kafka.annotation.EnableKafkaStreams;

/**
 * Kafka Streams of market-data (P3-T07): every instance runs the bar aggregation; Kafka spreads the partitions of
 * {@code md.bars.1m} over the instances (design.md 10.4). Settings: {@code spring.kafka.streams.*}
 * (application.yml).
 */
@Configuration(proxyBeanMethods = false)
@EnableKafkaStreams
public class BarAggregationConfig {

    @Bean
    KStream<String, Bar> barAggregation(
            StreamsBuilder builder,
            Environment environment,
            MarketDataProperties properties,
            ObjectProvider<Clock> clock) {
        return BarAggregationTopology.build(
                builder,
                barSerde(environment),
                BarAggregationTopology.graceFor(properties.getBars().getBackfillMax()),
                clock.getIfAvailable(Clock::systemUTC));
    }

    /** Avro through Apicurio, with the same settings as the services' producers and consumers (common-kafka). */
    static AvroSerde<Bar> barSerde(Environment environment) {
        AvroSerde<Bar> serde = new AvroSerde<>();
        serde.configure(
                Map.of(
                        "apicurio.registry.url", environment.getRequiredProperty("apicurio.registry.url"),
                        "apicurio.registry.artifact-resolver-strategy", DeadLetterAwareTopicIdStrategy.class.getName(),
                        "apicurio.registry.auto-register", "false",
                        "apicurio.registry.use-specific-avro-reader", "true",
                        "apicurio.registry.http.adapter", "JDK"),
                false);
        return serde;
    }
}
