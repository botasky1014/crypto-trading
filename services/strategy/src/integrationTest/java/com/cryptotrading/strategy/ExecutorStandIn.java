package com.cryptotrading.strategy;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * order's internal order API, ledger's balances and Keycloak's token endpoint for the order executor tests (P7-T09).
 * Orders are idempotent by key as in order: the same key gets the same order id.
 */
final class ExecutorStandIn implements AutoCloseable {

    static final Pattern KEY = Pattern.compile("\"idempotencyKey\":\"([^\"]+)\"");

    /** Request bodies of POST /internal/orders. */
    final List<String> orders = new CopyOnWriteArrayList<>();
    /** Order id by idempotency key. */
    final Map<String, Long> orderIds = new ConcurrentHashMap<>();
    /** Balances JSON by user id (default: none). */
    final Map<String, String> balances = new ConcurrentHashMap<>();
    /** Status code to answer orders with (202, or e.g. 400). */
    volatile int orderStatus = 202;
    /** Order ids of the cancel calls (P7-T08), in order. */
    final List<Long> cancels = new CopyOnWriteArrayList<>();
    /** What a cancel answers, by order id (default CANCEL_REQUESTED). */
    final Map<Long, String> cancelAnswers = new ConcurrentHashMap<>();

    private final AtomicLong ids = new AtomicLong(500);
    private final HttpServer server;

    ExecutorStandIn() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext(
                "/token",
                exchange -> send(
                        exchange,
                        200,
                        "{\"access_token\":\"svc-strategy\",\"token_type\":\"Bearer\",\"expires_in\":300}"));
        server.createContext("/internal/orders", this::order);
        server.createContext("/internal/accounts", this::balances);
        server.createContext("/internal/users", this::cancel);
        server.start();
    }

    String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    void clear() {
        orders.clear();
        orderIds.clear();
        balances.clear();
        orderStatus = 202;
        cancels.clear();
        cancelAnswers.clear();
    }

    private void order(HttpExchange exchange) throws IOException {
        String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        orders.add(body);
        if (orderStatus != 202) {
            send(exchange, orderStatus, "{\"code\":\"VALIDATION_FAILED\"}");
            return;
        }
        Matcher key = KEY.matcher(body);
        String idempotencyKey = key.find() ? key.group(1) : "none";
        long id = orderIds.computeIfAbsent(idempotencyKey, k -> ids.incrementAndGet());
        send(
                exchange,
                202,
                "{\"orderId\":" + id + ",\"status\":\"FUNDS_FROZEN\",\"finished\":false,\"qty\":null,"
                        + "\"filledQty\":\"0\",\"rejectReason\":null}");
    }

    /** POST /internal/users/{userId}/orders/{orderId}/cancel. */
    private void cancel(HttpExchange exchange) throws IOException {
        String[] path = exchange.getRequestURI().getPath().split("/", -1);
        long orderId = Long.parseLong(path[5]);
        cancels.add(orderId);
        String status = cancelAnswers.getOrDefault(orderId, "CANCEL_REQUESTED");
        send(
                exchange,
                200,
                "{\"orderId\":" + orderId + ",\"status\":\"" + status + "\",\"finished\":"
                        + !"CANCEL_REQUESTED".equals(status) + ",\"qty\":\"0.001\",\"filledQty\":\"0\","
                        + "\"rejectReason\":null}");
    }

    private void balances(HttpExchange exchange) throws IOException {
        String userId = exchange.getRequestURI().getPath().split("/", -1)[3];
        send(exchange, 200, balances.getOrDefault(userId, "[]"));
    }

    private static void send(HttpExchange exchange, int status, String json) throws IOException {
        byte[] body = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, body.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(body);
        }
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
