package com.cryptotrading.order;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.test.context.DynamicPropertyRegistry;

/**
 * Stand-in for Keycloak's token endpoint and ledger's freeze API (one JDK HTTP server for the test JVM). Freezes are
 * idempotent per order like the real ones; users in {@link #INSUFFICIENT} get 409 INSUFFICIENT_BALANCE. Users in
 * {@link #BALANCES} have a real balance of the frozen asset: a freeze takes from it or gets 409, a release gives it back
 * (key scenario 5, P5-T10).
 */
final class LedgerFreezeStub {

    static final String TOKEN_PATH = "/realms/crypto-trading/protocol/openid-connect/token";
    static final String FREEZES = "/internal/freezes";

    record Freeze(long orderId, String userId, String asset, BigDecimal amount) {}

    static final HttpServer SERVER = start();
    /** Every freeze call, including repeated ones. */
    static final List<Freeze> CALLS = new CopyOnWriteArrayList<>();

    static final Map<Long, Freeze> FROZEN = new ConcurrentHashMap<>();
    static final Set<String> INSUFFICIENT = ConcurrentHashMap.newKeySet();
    /** Available balance per user (any asset); guarded by the class lock. */
    static final Map<String, BigDecimal> BALANCES = new ConcurrentHashMap<>();

    private static final Pattern FIELD = Pattern.compile("\"(\\w+)\"\\s*:\\s*\"?([^\",}]+)\"?");

    private LedgerFreezeStub() {}

    static void register(DynamicPropertyRegistry registry) {
        String base = "http://127.0.0.1:" + SERVER.getAddress().getPort();
        registry.add("crypto-trading.internal-client.client-secret", () -> "test-secret");
        registry.add("crypto-trading.internal-client.token-uri", () -> base + TOKEN_PATH);
        registry.add("crypto-trading.internal-client.urls.ledger", () -> base);
    }

    static void reset() {
        CALLS.clear();
        FROZEN.clear();
        INSUFFICIENT.clear();
        BALANCES.clear();
    }

    static long callsFor(long orderId) {
        return CALLS.stream().filter(f -> f.orderId() == orderId).count();
    }

    private static HttpServer start() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
            server.createContext(
                    TOKEN_PATH,
                    exchange -> respond(
                            exchange, 200, "{\"access_token\":\"svc\",\"token_type\":\"Bearer\",\"expires_in\":300}"));
            server.createContext(FREEZES, LedgerFreezeStub::freezes);
            server.start();
            return server;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void freezes(HttpExchange exchange) throws IOException {
        if ("DELETE".equals(exchange.getRequestMethod())) {
            String path = exchange.getRequestURI().getPath();
            long orderId = Long.parseLong(path.substring(path.lastIndexOf('/') + 1));
            Freeze released = FROZEN.remove(orderId);
            if (released != null) {
                synchronized (LedgerFreezeStub.class) {
                    BALANCES.computeIfPresent(released.userId(), (user, available) -> available.add(released.amount()));
                }
            }
            respond(exchange, released == null ? 404 : 204, "");
            return;
        }
        String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        Map<String, String> fields = new HashMap<>();
        Matcher matcher = FIELD.matcher(body);
        while (matcher.find()) {
            fields.put(matcher.group(1), matcher.group(2).strip());
        }
        Freeze freeze = new Freeze(
                Long.parseLong(fields.get("orderId")),
                fields.get("userId"),
                fields.get("asset"),
                new BigDecimal(fields.get("amount")));
        CALLS.add(freeze);
        if (INSUFFICIENT.contains(freeze.userId())) {
            respond(exchange, 409, "{\"code\":\"INSUFFICIENT_BALANCE\",\"status\":409}");
            return;
        }
        boolean created;
        synchronized (LedgerFreezeStub.class) {
            BigDecimal available = BALANCES.get(freeze.userId());
            if (available != null
                    && !FROZEN.containsKey(freeze.orderId())
                    && available.compareTo(freeze.amount()) < 0) {
                respond(exchange, 409, "{\"code\":\"INSUFFICIENT_BALANCE\",\"status\":409}");
                return;
            }
            created = FROZEN.putIfAbsent(freeze.orderId(), freeze) == null;
            if (created && available != null) {
                BALANCES.put(freeze.userId(), available.subtract(freeze.amount()));
            }
        }
        respond(exchange, created ? 201 : 200, """
                {"orderId":%d,"userId":"%s","asset":"%s","amount":"%s","created":%s}
                """.formatted(
                        freeze.orderId(), freeze.userId(), freeze.asset(), freeze.amount(), created));
    }

    private static void respond(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders()
                .add("Content-Type", status >= 400 ? "application/problem+json" : "application/json");
        exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
        if (bytes.length > 0) {
            exchange.getResponseBody().write(bytes);
        }
        exchange.close();
    }
}
