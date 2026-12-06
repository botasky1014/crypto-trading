package com.cryptotrading.alpacamock.service.impl;

import com.cryptotrading.alpacamock.config.MockJson;
import com.cryptotrading.alpacamock.config.MockProperties;
import com.cryptotrading.alpacamock.model.dto.FaultSettings;
import com.cryptotrading.alpacamock.model.dto.TradeUpdateDto;
import com.cryptotrading.alpacamock.service.FaultService;
import com.cryptotrading.alpacamock.service.TradeUpdateStreamService;
import jakarta.annotation.PreDestroy;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.WebSocketSession;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;

/**
 * Alpaca's trade updates protocol (docs "Websocket Streaming", read 2026-12-02): {@code auth} (or the older
 * {@code authenticate}), then {@code listen} to {@code trade_updates}. Like the paper endpoint, every message
 * goes out as a binary frame holding JSON.
 *
 * <p>Events leave one at a time from a single thread, in the order the exchange published them; the faults of
 * {@code /admin/faults} (drop, duplicate, reorder) are applied there.
 */
@Service
public class TradeUpdateStreamServiceImpl implements TradeUpdateStreamService {

    private static final Logger log = LoggerFactory.getLogger(TradeUpdateStreamServiceImpl.class);

    private static final String TRADE_UPDATES = "trade_updates";

    private final FaultService faults;
    private final MockProperties properties;
    private final Map<String, Connection> connections = new ConcurrentHashMap<>();
    private final ScheduledExecutorService sender = Executors.newSingleThreadScheduledExecutor(runnable -> {
        Thread thread = new Thread(runnable, "trade-updates");
        thread.setDaemon(true);
        return thread;
    });

    // Only touched on the sender thread.
    private @Nullable TradeUpdateDto held;
    private @Nullable ScheduledFuture<?> heldTimeout;

    public TradeUpdateStreamServiceImpl(FaultService faults, MockProperties properties) {
        this.faults = faults;
        this.properties = properties;
    }

    @Override
    public void onOpen(WebSocketSession session) {
        Connection connection = new Connection(session, properties.getStreams());
        connections.put(connection.id(), connection);
    }

    @Override
    public void onMessage(WebSocketSession session, String payload) {
        Connection connection = connections.get(session.getId());
        if (connection == null) {
            return;
        }
        JsonNode request;
        try {
            request = MockJson.MAPPER.readTree(payload);
        } catch (JacksonException e) {
            log.info("Ignoring invalid trade updates request: {}", e.getOriginalMessage());
            return;
        }
        switch (request.path("action").asString("")) {
            case "auth" ->
                authenticate(
                        connection,
                        request.path("key").asString(""),
                        request.path("secret").asString(""));
            case "authenticate" ->
                authenticate(
                        connection,
                        request.path("data").path("key_id").asString(""),
                        request.path("data").path("secret_key").asString(""));
            case "listen" -> listen(connection, request);
            default -> log.info("Ignoring trade updates request with action '{}'", request.path("action"));
        }
    }

    @Override
    public void onClose(WebSocketSession session) {
        connections.remove(session.getId());
    }

    @Override
    public void publish(TradeUpdateDto update) {
        sender.execute(() -> deliver(update));
    }

    @Override
    public void clearPending() {
        sender.execute(() -> {
            held = null;
            cancelHeldTimeout();
        });
    }

    @Override
    public int disconnectAll() {
        List<Connection> open = new ArrayList<>(connections.values());
        open.forEach(c -> c.close(CloseStatus.GOING_AWAY));
        log.info("Closed {} trade updates connection(s)", open.size());
        return open.size();
    }

    @PreDestroy
    void shutdown() {
        sender.shutdownNow();
    }

    private void deliver(TradeUpdateDto update) {
        FaultSettings settings = faults.settings();
        if (settings.dropRate() > 0 && faults.draw() < settings.dropRate()) {
            log.info(
                    "Fault: dropped trade update {} of order {}",
                    update.event().value(),
                    update.order().id());
            return;
        }
        if (held == null && settings.reorderRate() > 0 && faults.draw() < settings.reorderRate()) {
            log.info(
                    "Fault: holding back trade update {} of order {}",
                    update.event().value(),
                    update.order().id());
            held = update;
            heldTimeout = sender.schedule(
                    this::releaseHeld,
                    properties.getStreams().getReorderMaxHold().toMillis(),
                    TimeUnit.MILLISECONDS);
            return;
        }
        send(update);
        releaseHeld();
        if (settings.duplicateRate() > 0 && faults.draw() < settings.duplicateRate()) {
            log.info(
                    "Fault: duplicated trade update {} of order {}",
                    update.event().value(),
                    update.order().id());
            send(update);
        }
    }

    private void releaseHeld() {
        TradeUpdateDto pending = held;
        held = null;
        cancelHeldTimeout();
        if (pending != null) {
            send(pending);
        }
    }

    private void cancelHeldTimeout() {
        ScheduledFuture<?> timeout = heldTimeout;
        heldTimeout = null;
        if (timeout != null) {
            timeout.cancel(false);
        }
    }

    private void send(TradeUpdateDto update) {
        Map<String, Object> message = new LinkedHashMap<>();
        message.put("stream", TRADE_UPDATES);
        message.put("data", update);
        String json = MockJson.MAPPER.writeValueAsString(message);
        for (Connection connection : connections.values()) {
            if (connection.authenticated && connection.listening) {
                connection.sendBinary(json);
            }
        }
    }

    private void authenticate(Connection connection, String key, String secret) {
        boolean accepted = properties.getAuth().accepts(key, secret);
        int limit = properties.getStreams().getTradeUpdatesConnectionsPerKey();
        if (accepted && limit > 0) {
            long sameKey = connections.values().stream()
                    .filter(c -> c != connection && c.authenticated && key.equals(c.keyId))
                    .count();
            accepted = sameKey < limit;
        }
        connection.authenticated = accepted;
        connection.keyId = accepted ? key : null;
        connection.sendBinary("{\"stream\":\"authorization\",\"data\":{\"action\":\"authenticate\",\"status\":\""
                + (accepted ? "authorized" : "unauthorized") + "\"}}");
    }

    private void listen(Connection connection, JsonNode request) {
        if (!connection.authenticated) {
            connection.sendBinary(
                    "{\"stream\":\"authorization\",\"data\":{\"action\":\"listen\",\"status\":\"unauthorized\"}}");
            return;
        }
        boolean wants = false;
        for (JsonNode stream : request.path("data").path("streams")) {
            wants |= TRADE_UPDATES.equals(stream.asString(""));
        }
        connection.listening = wants;
        connection.sendBinary("{\"stream\":\"listening\",\"data\":{\"streams\":["
                + (wants ? "\"" + TRADE_UPDATES + "\"" : "") + "]}}");
    }

    private static final class Connection extends StreamConnection {

        volatile boolean listening;

        Connection(WebSocketSession session, MockProperties.Streams settings) {
            super(session, settings);
        }
    }
}
