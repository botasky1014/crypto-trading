package com.cryptotrading.common.kafka;

import com.cryptotrading.events.marketdata.MarketQuote;
import com.cryptotrading.events.marketdata.MarketTrade;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.stereotype.Component;

/**
 * A service with common-kafka: one listener that works and one that always fails. Without a database: the
 * PostgreSQL driver and Flyway on this test classpath are for the outbox test (package com.cryptotrading.outboxit).
 */
@SpringBootApplication(excludeName = "org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration")
public class KafkaTestApplication {

    static final String TRADES = "md.trades";
    static final String QUOTES = "md.quotes";

    @Bean
    NewTopic trades() {
        return TopicBuilder.name(TRADES).partitions(6).build();
    }

    @Bean
    NewTopic tradesDlt() {
        return TopicBuilder.name(DeadLetterTopics.of(TRADES)).partitions(6).build();
    }

    @Bean
    NewTopic quotes() {
        return TopicBuilder.name(QUOTES).partitions(6).build();
    }

    @Bean
    NewTopic quotesDlt() {
        return TopicBuilder.name(DeadLetterTopics.of(QUOTES)).partitions(6).build();
    }

    @Component
    static class TradeListener {

        final BlockingQueue<ConsumerRecord<String, MarketTrade>> received = new LinkedBlockingQueue<>();

        @KafkaListener(topics = TRADES)
        void onTrade(ConsumerRecord<String, MarketTrade> record) {
            received.add(record);
        }
    }

    @Component
    static class FailingQuoteListener {

        final AtomicInteger calls = new AtomicInteger();

        @KafkaListener(topics = QUOTES)
        void onQuote(MarketQuote quote) {
            calls.incrementAndGet();
            throw new IllegalStateException("quote rejected: " + quote.getSymbol());
        }
    }
}
