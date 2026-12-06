package com.cryptotrading.marketdata.orderbook;

import com.cryptotrading.alpaca.model.marketdata.PriceLevel;
import com.cryptotrading.common.kafka.EventHeaders;
import com.cryptotrading.common.leader.LeaderState;
import com.cryptotrading.events.Topics;
import com.cryptotrading.events.marketdata.OrderBookSnapshot;
import com.cryptotrading.marketdata.config.MarketDataProperties;
import com.cryptotrading.marketdata.config.RedisKeys;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.DefaultTypedTuple;
import org.springframework.data.redis.core.RedisOperations;
import org.springframework.data.redis.core.SessionCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ZSetOperations.TypedTuple;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Coalesced publishing of the local order books (design.md 5.2.4): every {@code
 * market-data.orderbook.publish-interval} (200 ms) each book that changed is written to Redis {@code
 * md:book:{symbol}:bids/asks} (best {@code depth} levels, replaced atomically) and sent to {@code md.orderbook}
 * (key = symbol, header {@code x-leader-epoch}). Many stream updates in between cost one write and one message.
 */
@Component
public class OrderBookPublisher {

    private static final Logger log = LoggerFactory.getLogger(OrderBookPublisher.class);

    static final String PRODUCER = "market-data";

    private final OrderBooks books;
    private final StringRedisTemplate redis;
    private final KafkaTemplate<String, Object> kafka;
    private final LeaderState leader;
    private final MarketDataProperties properties;
    private final MeterRegistry meters;
    private final Clock clock;

    public OrderBookPublisher(
            OrderBooks books,
            StringRedisTemplate redis,
            KafkaTemplate<String, Object> kafka,
            LeaderState leader,
            MarketDataProperties properties,
            MeterRegistry meters,
            ObjectProvider<Clock> clock) {
        this.books = books;
        this.redis = redis;
        this.kafka = kafka;
        this.leader = leader;
        this.properties = properties;
        this.meters = meters;
        this.clock = clock.getIfAvailable(Clock::systemUTC);
    }

    @Scheduled(fixedDelayString = "${market-data.orderbook.publish-interval:200ms}")
    public void publishChanged() {
        OptionalLong epoch = leader.epoch();
        if (epoch.isEmpty()) {
            return;
        }
        int depth = properties.getOrderbook().getDepth();
        for (LocalOrderBook book : books.all()) {
            LocalOrderBook.Snapshot snapshot = book.takeChanged(depth);
            if (snapshot != null) {
                writeRedis(snapshot);
                send(snapshot, epoch.getAsLong());
            }
        }
    }

    private void writeRedis(LocalOrderBook.Snapshot snapshot) {
        String bidsKey = RedisKeys.bookBids(snapshot.symbol());
        String asksKey = RedisKeys.bookAsks(snapshot.symbol());
        Set<TypedTuple<String>> bids = tuples(snapshot.bids());
        Set<TypedTuple<String>> asks = tuples(snapshot.asks());
        try {
            // MULTI / EXEC: readers never see a half-written book.
            redis.execute(new SessionCallback<List<Object>>() {
                @Override
                @SuppressWarnings("unchecked") // the template's operations are typed <String, String>
                public <K, V> List<Object> execute(RedisOperations<K, V> operations) {
                    RedisOperations<String, String> ops = (RedisOperations<String, String>) operations;
                    ops.multi();
                    ops.delete(List.of(bidsKey, asksKey));
                    if (!bids.isEmpty()) {
                        ops.opsForZSet().add(bidsKey, bids);
                    }
                    if (!asks.isEmpty()) {
                        ops.opsForZSet().add(asksKey, asks);
                    }
                    return ops.exec();
                }
            });
        } catch (DataAccessException e) {
            meters.counter("md.publish.failed", "topic", "redis-orderbook").increment();
            log.warn("Could not write the order book of {} to Redis: {}", snapshot.symbol(), e.getMessage());
        }
    }

    private static Set<TypedTuple<String>> tuples(List<PriceLevel> levels) {
        Set<TypedTuple<String>> tuples = new LinkedHashSet<>();
        for (PriceLevel level : levels) {
            String member = level.price().toPlainString() + ":" + level.size().toPlainString();
            tuples.add(new DefaultTypedTuple<>(member, level.price().doubleValue()));
        }
        return tuples;
    }

    private void send(LocalOrderBook.Snapshot snapshot, long epoch) {
        OrderBookSnapshot event = OrderBookSnapshot.newBuilder()
                .setEventId(UUID.randomUUID())
                .setOccurredAt(clock.instant().truncatedTo(ChronoUnit.MICROS))
                .setProducer(PRODUCER)
                .setSymbol(snapshot.symbol())
                .setTime(Objects.requireNonNull(snapshot.time(), "a ready book has a time")
                        .truncatedTo(ChronoUnit.MICROS))
                .setBids(levels(snapshot.bids()))
                .setAsks(levels(snapshot.asks()))
                .build();
        ProducerRecord<String, Object> record = new ProducerRecord<>(Topics.MD_ORDERBOOK, snapshot.symbol(), event);
        EventHeaders.setLeaderEpoch(record.headers(), epoch);
        meters.counter("md.messages", "type", "orderbook", "symbol", snapshot.symbol())
                .increment();
        try {
            var _ = kafka.send(record).whenComplete((result, error) -> {
                if (error != null) {
                    failed(snapshot.symbol(), error);
                }
            });
        } catch (RuntimeException e) {
            failed(snapshot.symbol(), e);
        }
    }

    private static List<com.cryptotrading.events.marketdata.PriceLevel> levels(List<PriceLevel> levels) {
        return levels.stream()
                .map(level -> new com.cryptotrading.events.marketdata.PriceLevel(level.price(), level.size()))
                .toList();
    }

    private void failed(String symbol, Throwable error) {
        meters.counter("md.publish.failed", "topic", Topics.MD_ORDERBOOK).increment();
        log.warn("Could not publish {} of {}: {}", Topics.MD_ORDERBOOK, symbol, error.toString());
    }
}
