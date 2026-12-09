package com.cryptotrading.strategy;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * market-data's internal bar history and Keycloak's token endpoint for the sharding tests (P7-T05): 5-minute bars of
 * BTC/USD held in memory (start → close), served like {@code GET /internal/market/{symbol}/bars} (start in [from, to)).
 */
final class MarketDataStandIn implements AutoCloseable {

    final ConcurrentSkipListMap<Instant, String> bars = new ConcurrentSkipListMap<>();
    /** Query strings of the bar requests, with the Authorization header. */
    final List<String> requests = new CopyOnWriteArrayList<>();

    private final HttpServer server;

    MarketDataStandIn() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext(
                "/token",
                exchange -> send(
                        exchange, "{\"access_token\":\"svc-strategy\",\"token_type\":\"Bearer\",\"expires_in\":300}"));
        server.createContext("/internal/market/BTC-USD/bars", this::bars);
        server.start();
    }

    String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    private void bars(HttpExchange exchange) throws IOException {
        String query = exchange.getRequestURI().getRawQuery();
        requests.add(URLDecoder.decode(query, StandardCharsets.UTF_8) + " auth="
                + exchange.getRequestHeaders().getFirst("Authorization"));
        Map<String, String> params = new HashMap<>();
        for (String pair : query.split("&", -1)) {
            String[] kv = pair.split("=", 2);
            params.put(kv[0], URLDecoder.decode(kv[1], StandardCharsets.UTF_8));
        }
        Instant from = params.containsKey("from") ? Instant.parse(params.get("from")) : Instant.EPOCH;
        Instant to = params.containsKey("to") ? Instant.parse(params.get("to")) : Instant.now();
        List<String> rows = new ArrayList<>();
        bars.subMap(from, true, to, false)
                .forEach((start, close) -> rows.add("{\"time\":\"" + start + "\",\"open\":\"" + close + "\",\"high\":\""
                        + close + "\",\"low\":\"" + close + "\",\"close\":\"" + close
                        + "\",\"volume\":\"1\",\"vwap\":null,\"tradeCount\":null}"));
        send(exchange, "[" + String.join(",", rows) + "]");
    }

    private static void send(HttpExchange exchange, String json) throws IOException {
        byte[] body = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, body.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(body);
        }
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
