package com.cryptotrading.account;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.test.context.DynamicPropertyRegistry;

/**
 * Stand-in for Keycloak's token endpoint and ledger's provision API (one JDK HTTP server for the whole test JVM).
 * ledger is idempotent like the real one: a user is "newly funded" only on the first successful call. Behaviour per
 * user: {@link #insufficient} answers INSUFFICIENT_PLATFORM_FUNDS, {@link #failNext} answers 500 that many times.
 */
public final class LedgerStub {

    static final String TOKEN_PATH = "/realms/crypto-trading/protocol/openid-connect/token";
    static final String PROVISION_PREFIX = "/internal/accounts/";

    static final HttpServer SERVER = start();
    static final AtomicInteger TOKEN_REQUESTS = new AtomicInteger();
    /** Every provision call: user id and the Authorization header it carried. */
    static final List<Map.Entry<String, String>> PROVISION_CALLS = new CopyOnWriteArrayList<>();

    static final Set<String> FUNDED = ConcurrentHashMap.newKeySet();
    static final Set<String> INSUFFICIENT = ConcurrentHashMap.newKeySet();
    static final Map<String, AtomicInteger> FAILURES = new ConcurrentHashMap<>();

    private LedgerStub() {}

    public static void register(DynamicPropertyRegistry registry) {
        String base = "http://127.0.0.1:" + SERVER.getAddress().getPort();
        registry.add("crypto-trading.internal-client.client-secret", () -> "test-secret");
        registry.add("crypto-trading.internal-client.token-uri", () -> base + TOKEN_PATH);
        registry.add("crypto-trading.internal-client.urls.ledger", () -> base);
    }

    static void insufficient(String userId) {
        INSUFFICIENT.add(userId);
    }

    static void failNext(String userId, int times) {
        FAILURES.put(userId, new AtomicInteger(times));
    }

    static long provisionCalls(String userId) {
        return PROVISION_CALLS.stream().filter(c -> c.getKey().equals(userId)).count();
    }

    private static HttpServer start() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
            server.createContext(TOKEN_PATH, exchange -> {
                int n = TOKEN_REQUESTS.incrementAndGet();
                respond(
                        exchange,
                        200,
                        "{\"access_token\":\"svc-token-" + n + "\",\"token_type\":\"Bearer\",\"expires_in\":300}");
            });
            server.createContext(PROVISION_PREFIX, LedgerStub::provision);
            server.start();
            return server;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void provision(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        String userId = path.substring(PROVISION_PREFIX.length(), path.length() - "/provision".length());
        PROVISION_CALLS.add(
                Map.entry(userId, String.valueOf(exchange.getRequestHeaders().getFirst("Authorization"))));
        AtomicInteger failures = FAILURES.get(userId);
        if (failures != null && failures.getAndDecrement() > 0) {
            respond(exchange, 500, "{\"code\":\"INTERNAL_ERROR\"}");
            return;
        }
        String status;
        boolean newly = false;
        String usd = "0";
        if (INSUFFICIENT.contains(userId)) {
            status = "INSUFFICIENT_PLATFORM_FUNDS";
        } else {
            status = "FUNDED";
            newly = FUNDED.add(userId);
            usd = "1000";
        }
        respond(exchange, 200, """
                {"userId":"%s","fundingStatus":"%s","newlyFunded":%s,
                 "balances":[{"asset":"USD","available":"%s","frozen":"0"}]}
                """.formatted(userId, status, newly, usd));
    }

    private static void respond(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }
}
