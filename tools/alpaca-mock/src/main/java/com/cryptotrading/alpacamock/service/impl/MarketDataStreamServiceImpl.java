package com.cryptotrading.alpacamock.service.impl;

import com.cryptotrading.alpacamock.config.MockJson;
import com.cryptotrading.alpacamock.config.MockProperties;
import com.cryptotrading.alpacamock.service.ExchangeService;
import com.cryptotrading.alpacamock.service.MarketDataStreamService;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.WebSocketSession;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Alpaca's crypto market data protocol (docs "Real-time Crypto Data", read 2026-12-02): {@code connected} on
 * open, {@code auth}, then {@code subscribe} / {@code unsubscribe} per channel with symbols or {@code *}. Every
 * reply and data message is a JSON array in a text frame. A new order book subscription first gets the whole
 * book ({@code r: true}), then the updates.
 */
@Service
public class MarketDataStreamServiceImpl implements MarketDataStreamService {

    private static final Logger log = LoggerFactory.getLogger(MarketDataStreamServiceImpl.class);

    /** Channel name to the {@code T} of its data messages. */
    private static final Map<String, String> CHANNELS =
            Map.of("trades", "t", "quotes", "q", "orderbooks", "o", "bars", "b");

    private static final List<String> CHANNEL_ORDER = List.of("trades", "quotes", "orderbooks", "bars");
    private static final String WILDCARD = "*";

    private final ExchangeService exchange;
    private final MockProperties properties;
    private final Map<String, Connection> connections = new ConcurrentHashMap<>();

    public MarketDataStreamServiceImpl(ExchangeService exchange, MockProperties properties) {
        this.exchange = exchange;
        this.properties = properties;
    }

    @Override
    public void onOpen(WebSocketSession session) {
        Connection connection = new Connection(session, properties.getStreams());
        connections.put(connection.id(), connection);
        connection.sendText("[{\"T\":\"success\",\"msg\":\"connected\"}]");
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
            sendError(connection, 400, "invalid syntax");
            return;
        }
        String action = request.path("action").asString("");
        switch (action) {
            case "auth" -> authenticate(connection, request);
            case "subscribe", "unsubscribe" -> subscribe(connection, request, action.equals("subscribe"));
            default -> sendError(connection, 400, "invalid syntax");
        }
    }

    @Override
    public void onClose(WebSocketSession session) {
        connections.remove(session.getId());
    }

    @Override
    public void broadcast(List<ObjectNode> messages) {
        if (messages.isEmpty()) {
            return;
        }
        for (Connection connection : connections.values()) {
            if (!connection.authenticated) {
                continue;
            }
            ArrayNode selected = MockJson.MAPPER.createArrayNode();
            for (ObjectNode message : messages) {
                if (connection.wants(
                        message.path("T").asString(""), message.path("S").asString(""))) {
                    selected.add(message);
                }
            }
            if (!selected.isEmpty()) {
                connection.sendText(MockJson.MAPPER.writeValueAsString(selected));
            }
        }
    }

    @Override
    public int disconnectAll() {
        List<Connection> open = new ArrayList<>(connections.values());
        open.forEach(c -> c.close(CloseStatus.GOING_AWAY));
        log.info("Closed {} market data connection(s)", open.size());
        return open.size();
    }

    private void authenticate(Connection connection, JsonNode request) {
        if (connection.authenticated) {
            sendError(connection, 403, "already authenticated");
            return;
        }
        String key = request.path("key").asString("");
        if (!properties.getAuth().accepts(key, request.path("secret").asString(""))) {
            sendError(connection, 402, "auth failed");
            return;
        }
        int limit = properties.getStreams().getMarketDataConnectionsPerKey();
        long sameKey = connections.values().stream()
                .filter(c -> c.authenticated && key.equals(c.keyId))
                .count();
        if (limit > 0 && sameKey >= limit) {
            sendError(connection, 406, "connection limit exceeded");
            connection.close(CloseStatus.POLICY_VIOLATION);
            return;
        }
        connection.keyId = key;
        connection.authenticated = true;
        connection.sendText("[{\"T\":\"success\",\"msg\":\"authenticated\"}]");
    }

    private void subscribe(Connection connection, JsonNode request, boolean add) {
        if (!connection.authenticated) {
            sendError(connection, 401, "not authenticated");
            return;
        }
        List<String> newBooks = new ArrayList<>();
        for (String channel : CHANNEL_ORDER) {
            Set<String> symbols = connection.channel(channel);
            for (JsonNode symbolNode : request.path(channel)) {
                String symbol = symbolNode.asString("");
                if (symbol.isEmpty()) {
                    continue;
                }
                if (add) {
                    if (symbols.add(symbol) && channel.equals("orderbooks")) {
                        newBooks.add(symbol);
                    }
                } else {
                    symbols.remove(symbol);
                }
            }
        }
        Map<String, Object> reply = new LinkedHashMap<>();
        reply.put("T", "subscription");
        for (String channel : CHANNEL_ORDER) {
            reply.put(channel, List.copyOf(connection.channel(channel)));
        }
        reply.put("updatedBars", List.of());
        reply.put("dailyBars", List.of());
        connection.sendText(MockJson.MAPPER.writeValueAsString(List.of(reply)));

        List<String> snapshotSymbols = newBooks.contains(WILDCARD)
                ? exchange.orderbookSymbols().stream().sorted().toList()
                : newBooks;
        for (String symbol : snapshotSymbols) {
            ObjectNode snapshot = exchange.orderbookSnapshot(symbol);
            if (snapshot != null) {
                connection.sendText(MockJson.MAPPER.writeValueAsString(
                        MockJson.MAPPER.createArrayNode().add(snapshot)));
            }
        }
    }

    private static void sendError(Connection connection, int code, String message) {
        ObjectNode error = MockJson.MAPPER.createObjectNode();
        error.put("T", "error");
        error.put("code", code);
        error.put("msg", message);
        connection.sendText(MockJson.MAPPER.writeValueAsString(
                MockJson.MAPPER.createArrayNode().add(error)));
    }

    private static final class Connection extends StreamConnection {

        final Map<String, Set<String>> subscriptions = new ConcurrentHashMap<>();

        Connection(WebSocketSession session, MockProperties.Streams settings) {
            super(session, settings);
            CHANNEL_ORDER.forEach(channel -> subscriptions.put(channel, ConcurrentHashMap.newKeySet()));
        }

        Set<String> channel(String name) {
            return Objects.requireNonNull(subscriptions.get(name), name);
        }

        boolean wants(String type, String symbol) {
            for (Map.Entry<String, String> channel : CHANNELS.entrySet()) {
                if (channel.getValue().equals(type)) {
                    Set<String> symbols = subscriptions.get(channel.getKey());
                    return symbols != null && (symbols.contains(symbol) || symbols.contains(WILDCARD));
                }
            }
            return false;
        }

        @Override
        public String toString() {
            return "market data connection " + id();
        }
    }
}
