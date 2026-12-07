package com.cryptotrading.marketdata.push;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.socket.CloseStatus;

/**
 * The connections of this instance and their channels (design.md 5.2.5). Keeps the latest message of every market
 * channel, so a new subscriber gets the current value right away. {@link #publish} only hands the message to the
 * connections ({@link PushSession#offer} never blocks), so one slow client does not hold up the others.
 */
@Component
public class PushHub implements SmartLifecycle {

    private final Set<PushSession> sessions = ConcurrentHashMap.newKeySet();
    private final Map<String, Set<PushSession>> subscribers = new ConcurrentHashMap<>();
    private final Map<String, Frame> latest = new ConcurrentHashMap<>();
    private final UserChannelRelay users;
    private volatile boolean running;

    public PushHub(UserChannelRelay users, MeterRegistry meters) {
        this.users = users;
        Gauge.builder("push.ws.connections.current", sessions, Set::size)
                .description("Browser WebSocket connections of this instance")
                .register(meters);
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
        latest.put(frame.channel(), frame);
        Set<PushSession> receivers = subscribers.get(frame.channel());
        if (receivers != null) {
            for (PushSession session : receivers) {
                session.offer(frame);
            }
        }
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
