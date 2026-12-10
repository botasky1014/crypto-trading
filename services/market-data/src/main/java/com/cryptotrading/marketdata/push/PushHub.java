package com.cryptotrading.marketdata.push;

import com.cryptotrading.common.observability.metrics.MarketMetrics;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.socket.CloseStatus;

/**
 * The connections of this instance and their channels (design.md 5.2.5). Keeps the latest message of every market
 * channel (the last 50 trades of a trades channel), so a new subscriber gets the current value right away. {@link #publish} only hands the message to the
 * connections ({@link PushSession#offer} never blocks), so one slow client does not hold up the others.
 */
@Component
public class PushHub implements SmartLifecycle {

    private final Set<PushSession> sessions = ConcurrentHashMap.newKeySet();
    private final Map<String, Set<PushSession>> subscribers = new ConcurrentHashMap<>();
    private final Map<String, Frame> latest = new ConcurrentHashMap<>();
    /** The last trades per trades channel, oldest first, for new subscribers. */
    private final Map<String, Deque<Frame>> recentTrades = new ConcurrentHashMap<>();

    private final UserChannelRelay users;
    private final MarketMetrics metrics;
    private volatile boolean running;

    public PushHub(UserChannelRelay users, MeterRegistry meters) {
        this.users = users;
        this.metrics = new MarketMetrics(meters);
        metrics.pushConnections(sessions, Set::size);
        metrics.pushUsers(sessions, PushHub::distinctUsers);
    }

    void register(PushSession session) {
        sessions.add(session);
        users.register(session);
    }

    void unregister(PushSession session) {
        sessions.remove(session);
        for (String channel : session.channels()) {
            unsubscribe(session, channel);
        }
        users.unregister(session);
    }

    /** False when the connection has too many channels. */
    boolean subscribe(PushSession session, String channel) {
        if (!session.addChannel(channel)) {
            return false;
        }
        subscribers.computeIfAbsent(channel, c -> ConcurrentHashMap.newKeySet()).add(session);
        Frame current = latest.get(channel);
        if (current != null) {
            // May be old: what it shows is the current value, not how fast data arrives.
            session.offer(current.unmeasured());
            metrics.pushOffered(kind(current), 1);
        }
        Deque<Frame> trades = recentTrades.get(channel);
        if (trades != null) {
            List<Frame> copy;
            synchronized (trades) {
                copy = List.copyOf(trades);
            }
            copy.forEach(trade -> session.offer(trade.unmeasured()));
            metrics.pushOffered(kind(Frame.Kind.TRADES), copy.size());
        }
        return true;
    }

    void unsubscribe(PushSession session, String channel) {
        session.removeChannel(channel);
        subscribers.computeIfPresent(channel, (c, set) -> {
            set.remove(session);
            return set.isEmpty() ? null : set;
        });
    }

    /** A market message: kept as the channel's latest value and offered to its subscribers. */
    void publish(Frame frame) {
        if (frame.kind() == Frame.Kind.TRADES) {
            Deque<Frame> trades = recentTrades.computeIfAbsent(frame.channel(), c -> new ArrayDeque<>());
            synchronized (trades) {
                trades.addLast(frame);
                while (trades.size() > PushSession.MAX_TRADES) {
                    trades.removeFirst();
                }
            }
        } else {
            latest.put(frame.channel(), frame);
        }
        Set<PushSession> receivers = subscribers.get(frame.channel());
        if (receivers != null) {
            for (PushSession session : receivers) {
                session.offer(frame);
            }
            metrics.pushOffered(kind(frame), receivers.size());
        }
    }

    private static double distinctUsers(Set<PushSession> sessions) {
        return sessions.stream().map(PushSession::userId).distinct().count();
    }

    /** The push metrics' kind of a market message ({@link MarketMetrics#PUSH_KINDS}). */
    static String kind(Frame frame) {
        return kind(frame.kind());
    }

    static String kind(Frame.Kind kind) {
        return kind.name().toLowerCase(Locale.ROOT);
    }

    int connections() {
        return sessions.size();
    }

    @Override
    public void start() {
        running = true;
    }

    /**
     * Before the web server stops: closes every connection with 1001 (going away), so browsers reconnect to another
     * instance right away.
     */
    @Override
    public void stop() {
        running = false;
        for (PushSession session : sessions) {
            session.close(CloseStatus.GOING_AWAY);
        }
    }

    @Override
    public boolean isRunning() {
        return running;
    }
}
