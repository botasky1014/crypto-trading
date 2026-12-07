package com.cryptotrading.marketdata.push;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.StringJoiner;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import org.springframework.web.reactive.socket.CloseStatus;
import reactor.core.publisher.Flux;
import reactor.core.scheduler.Scheduler;

/**
 * One browser connection (design.md 5.2.5). Producers (Kafka, Redis) only {@link #offer} messages, which never
 * blocks: market messages replace the pending message of their channel, so a slow client keeps only the latest value
 * per channel and costs the producers nothing. The connection takes what is pending on every tick, and only when it
 * can write: ticks that arrive while the client is still busy are dropped.
 */
final class PushSession {

    /** Settings shared by all connections. */
    record Settings(Duration tickerInterval, Duration bookInterval, int maxChannels, int maxQueuedMessages) {}

    private final String id;
    private final String userId;
    private final Settings settings;
    private final Consumer<CloseStatus> closer;

    /** Trades kept per channel between two sends; older ones are dropped (a slow client skips trades). */
    static final int MAX_TRADES = 50;

    private final Set<String> channels = ConcurrentHashMap.newKeySet();
    /** Trades per channel not sent yet, oldest first. */
    private final Map<String, Deque<Frame>> pendingTrades = new ConcurrentHashMap<>();
    /** Latest ticker and bars message per channel, not sent yet. */
    private final Map<String, Frame> pendingFast = new ConcurrentHashMap<>();
    /** Latest order book per channel, not sent yet. */
    private final Map<String, Frame> pendingBooks = new ConcurrentHashMap<>();
    /** Messages delivered one by one: replies and private notifications. */
    private final Queue<Frame> queue = new ConcurrentLinkedQueue<>();

    private final AtomicInteger queued = new AtomicInteger();
    /** Order books go out on every n-th tick. */
    private final long bookEvery;

    PushSession(String id, String userId, Settings settings, Consumer<CloseStatus> closer) {
        this.id = id;
        this.userId = userId;
        this.settings = settings;
        this.closer = closer;
        this.bookEvery = Math.max(
                1, settings.bookInterval().toNanos() / settings.tickerInterval().toNanos());
    }

    String id() {
        return id;
    }

    String userId() {
        return userId;
    }

    Set<String> channels() {
        return Set.copyOf(channels);
    }

    /** Adds a channel; false when the connection already has the maximum number of channels. */
    boolean addChannel(String channel) {
        if (channels.contains(channel)) {
            return true;
        }
        if (channels.size() >= settings.maxChannels()) {
            return false;
        }
        channels.add(channel);
        return true;
    }

    void removeChannel(String channel) {
        channels.remove(channel);
        pendingFast.remove(channel);
        pendingBooks.remove(channel);
        pendingTrades.remove(channel);
    }

    /** Never blocks. A connection whose queue is full is closed (it reconnects and loads the state again). */
    void offer(Frame frame) {
        switch (frame.kind()) {
            case TICKER, BARS -> pendingFast.put(frame.channel(), frame);
            case BOOK -> pendingBooks.put(frame.channel(), frame);
            case TRADES ->
                pendingTrades.compute(frame.channel(), (channel, trades) -> {
                    Deque<Frame> list = trades == null ? new ArrayDeque<>() : trades;
                    list.addLast(frame);
                    while (list.size() > MAX_TRADES) {
                        list.removeFirst();
                    }
                    return list;
                });
            case USER, CONTROL -> {
                if (queued.incrementAndGet() > settings.maxQueuedMessages()) {
                    queued.decrementAndGet();
                    close(CloseStatus.SERVICE_OVERLOAD.withReason("Too many messages waiting"));
                    return;
                }
                queue.add(frame);
            }
        }
    }

    void close(CloseStatus status) {
        closer.accept(status);
    }

    /**
     * Everything to send at tick {@code tick} (0, 1, 2, ... one per ticker interval): queued messages first, then at
     * most one message per channel; order books only on every n-th tick.
     */
    List<Frame> drain(long tick) {
        List<Frame> frames = new ArrayList<>();
        Frame next;
        while ((next = queue.poll()) != null) {
            queued.decrementAndGet();
            frames.add(next);
        }
        takeAll(pendingFast, frames);
        takeTrades(frames);
        if (tick % bookEvery == 0) {
            takeAll(pendingBooks, frames);
        }
        return frames;
    }

    /** One message per channel: {@code {"ch":"trades:BTC/USD","data":[trade, ...]}}, oldest first. */
    private void takeTrades(List<Frame> into) {
        for (String channel : List.copyOf(pendingTrades.keySet())) {
            Deque<Frame> trades = pendingTrades.remove(channel);
            if (trades == null || trades.isEmpty()) {
                continue;
            }
            StringJoiner list = new StringJoiner(",", "{\"ch\":" + PushFrames.quote(channel) + ",\"data\":[", "]}");
            trades.forEach(trade -> list.add(trade.json()));
            Frame last = trades.getLast();
            into.add(new Frame(channel, list.toString(), Frame.Kind.TRADES, last.symbol(), last.sourceTime()));
        }
    }

    private static void takeAll(Map<String, Frame> pending, List<Frame> into) {
        for (String channel : List.copyOf(pending.keySet())) {
            Frame frame = pending.remove(channel);
            if (frame != null) {
                into.add(frame);
            }
        }
    }

    /**
     * The messages of this connection: one {@link #drain} per tick of the ticker interval. A tick is only taken
     * when the writer asks for more (prefetch 0), so nothing piles up behind a slow client.
     */
    Flux<Frame> output(Scheduler scheduler) {
        return Flux.interval(settings.tickerInterval(), scheduler)
                .onBackpressureDrop()
                .concatMap(tick -> Flux.fromIterable(drain(tick)), 0);
    }
}
