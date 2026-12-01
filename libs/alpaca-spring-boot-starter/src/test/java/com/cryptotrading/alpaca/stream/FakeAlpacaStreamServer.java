package com.cryptotrading.alpaca.stream;

import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.eclipse.jetty.server.Server;
import org.eclipse.jetty.server.ServerConnector;
import org.eclipse.jetty.server.handler.ContextHandler;
import org.eclipse.jetty.websocket.api.Callback;
import org.eclipse.jetty.websocket.api.Session;
import org.eclipse.jetty.websocket.server.WebSocketUpgradeHandler;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Local WebSocket server that speaks Alpaca's two stream protocols, as documented (read 2026-12-02):
 * {@code /v1beta3/crypto/us} (market data: text frames, JSON arrays) and {@code /stream} (trade updates:
 * binary frames, JSON objects). Tests push messages, drop connections or make the server silent.
 */
public final class FakeAlpacaStreamServer implements AutoCloseable {

    public static final String KEY_ID = "PKSTREAMTESTKEY000001";
    public static final String SECRET_KEY = "stream-secret-must-never-be-logged";

    private final JsonMapper mapper = JsonMapper.builder().build();
    private final Server server = new Server();
    private final ServerConnector connector = new ServerConnector(server);
    private final List<Endpoint> marketData = new CopyOnWriteArrayList<>();
    private final List<Endpoint> tradeUpdates = new CopyOnWriteArrayList<>();
    /** Every message received by the server, per path, in order. */
    final List<String> receivedMarketData = new CopyOnWriteArrayList<>();

    final List<String> receivedTradeUpdates = new CopyOnWriteArrayList<>();
    final AtomicInteger marketDataConnections = new AtomicInteger();
    final AtomicInteger tradeUpdateConnections = new AtomicInteger();
    final List<Long> connectionTimes = new CopyOnWriteArrayList<>();

    /** When true, new connections get no answer at all (not even "connected"). */
    volatile boolean silent;

    public FakeAlpacaStreamServer() throws Exception {
        connector.setPort(0);
        server.addConnector(connector);
        ContextHandler context = new ContextHandler("/");
        context.setHandler(WebSocketUpgradeHandler.from(server, context, container -> {
            container.addMapping("/v1beta3/crypto/us", (request, response, callback) -> new Endpoint(true));
            container.addMapping("/stream", (request, response, callback) -> new Endpoint(false));
        }));
        server.setHandler(context);
        server.start();
    }

    public URI marketDataUri() {
        return URI.create("ws://localhost:" + connector.getLocalPort() + "/v1beta3/crypto/us");
    }

    public URI tradeUpdatesUri() {
        return URI.create("ws://localhost:" + connector.getLocalPort() + "/stream");
    }

    /** Sends a market data message (a JSON array) to every open connection. */
    void pushMarketData(String json) {
        marketData.forEach(endpoint -> endpoint.sendText(json));
    }

    /** Sends a trade updates message (a JSON object) as a binary frame, like the paper endpoint. */
    void pushTradeUpdate(String json) {
        tradeUpdates.forEach(endpoint -> endpoint.sendBinary(json));
    }

    /** Closes every connection with a close frame (going away). */
    void closeAll() {
        all().forEach(endpoint -> endpoint.session().close(1001, "going away", Callback.NOOP));
    }

    /** Drops every connection without a close frame. */
    void dropAll() {
        all().forEach(endpoint -> endpoint.session().disconnect());
    }

    /** Subscriptions of the newest market data connection, by channel. */
    Map<String, Set<String>> subscriptions() {
        return marketData.isEmpty() ? Map.of() : marketData.getLast().subscriptions;
    }

    @Override
    public void close() throws Exception {
        server.stop();
    }

    private List<Endpoint> all() {
        List<Endpoint> endpoints = new ArrayList<>(marketData);
        endpoints.addAll(tradeUpdates);
        return endpoints;
    }

    public final class Endpoint implements Session.Listener.AutoDemanding {

        private final boolean isMarketData;
        private final Map<String, Set<String>> subscriptions = new LinkedHashMap<>();
        private volatile Session session;
        private boolean authenticated;

        Endpoint(boolean isMarketData) {
            this.isMarketData = isMarketData;
            for (String channel : MarketDataStream.CHANNELS) {
                subscriptions.put(channel, new LinkedHashSet<>());
            }
        }

        Session session() {
            return session;
        }

        @Override
        public void onWebSocketOpen(Session opened) {
            session = opened;
            connectionTimes.add(System.nanoTime());
            if (isMarketData) {
                marketDataConnections.incrementAndGet();
                marketData.add(this);
                if (!silent) {
                    sendText("[{\"T\":\"success\",\"msg\":\"connected\"}]");
                }
            } else {
                tradeUpdateConnections.incrementAndGet();
                tradeUpdates.add(this);
            }
        }

        @Override
        public void onWebSocketText(String message) {
            onMessage(message);
        }

        @Override
        public void onWebSocketBinary(ByteBuffer payload, org.eclipse.jetty.websocket.api.Callback callback) {
            onMessage(StandardCharsets.UTF_8.decode(payload).toString());
            callback.succeed();
        }

        @Override
        public void onWebSocketClose(int statusCode, String reason) {
            marketData.remove(this);
            tradeUpdates.remove(this);
        }

        private void onMessage(String message) {
            (isMarketData ? receivedMarketData : receivedTradeUpdates).add(message);
            if (silent) {
                return;
            }
            JsonNode request = mapper.readTree(message);
            String action = request.path("action").asString("");
            boolean validKey = KEY_ID.equals(request.path("key").asString(""))
                    && SECRET_KEY.equals(request.path("secret").asString(""));
            if (isMarketData) {
                switch (action) {
                    case "auth" -> {
                        authenticated = validKey;
                        sendText(
                                validKey
                                        ? "[{\"T\":\"success\",\"msg\":\"authenticated\"}]"
                                        : "[{\"T\":\"error\",\"code\":402,\"msg\":\"auth failed\"}]");
                    }
                    case "subscribe", "unsubscribe" -> {
                        if (!authenticated) {
                            sendText("[{\"T\":\"error\",\"code\":401,\"msg\":\"not authenticated\"}]");
                            return;
                        }
                        for (String channel : MarketDataStream.CHANNELS) {
                            request.path(channel).forEach(symbol -> {
                                if (action.equals("subscribe")) {
                                    subscriptions.get(channel).add(symbol.asString());
                                } else {
                                    subscriptions.get(channel).remove(symbol.asString());
                                }
                            });
                        }
                        Map<String, Object> reply = new LinkedHashMap<>();
                        reply.put("T", "subscription");
                        subscriptions.forEach((channel, symbols) -> reply.put(channel, List.copyOf(symbols)));
                        reply.put("updatedBars", List.of());
                        reply.put("dailyBars", List.of());
                        sendText(mapper.writeValueAsString(List.of(reply)));
                    }
                    default -> sendText("[{\"T\":\"error\",\"code\":400,\"msg\":\"invalid syntax\"}]");
                }
            } else {
                switch (action) {
                    case "auth" -> {
                        authenticated = validKey;
                        sendBinary("{\"stream\":\"authorization\",\"data\":{\"status\":\""
                                + (validKey ? "authorized" : "unauthorized") + "\",\"action\":\"authenticate\"}}");
                    }
                    case "listen" ->
                        sendBinary(
                                authenticated
                                        ? "{\"stream\":\"listening\",\"data\":{\"streams\":[\"trade_updates\"]}}"
                                        : "{\"stream\":\"authorization\",\"data\":{\"status\":\"unauthorized\",\"action\":\"listen\"}}");
                    default -> {
                        // ignored
                    }
                }
            }
        }

        void sendText(String text) {
            Session open = session;
            if (open != null && open.isOpen()) {
                open.sendText(text, Callback.NOOP);
            }
        }

        void sendBinary(String text) {
            Session open = session;
            if (open != null && open.isOpen()) {
                open.sendBinary(ByteBuffer.wrap(text.getBytes(StandardCharsets.UTF_8)), Callback.NOOP);
            }
        }
    }
}
