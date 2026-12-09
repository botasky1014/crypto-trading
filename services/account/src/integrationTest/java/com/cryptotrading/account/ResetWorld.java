package com.cryptotrading.account;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.jspecify.annotations.Nullable;
import org.springframework.test.context.DynamicPropertyRegistry;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Stand-in for ledger and order as an account reset sees them (P6-T07), one JDK HTTP server: balances per user,
 * open orders that cancel-all cancels on the next call, market sells that are FUNDS_FROZEN (the amount frozen) when
 * placed and FILLED at {@value #PRICE} USD (settled) the second time the balances are read, and ledger's reset (409 RESET_NOT_READY while
 * anything is frozen, dust and USD to PLATFORM, 1,000 USD again unless {@link #PLATFORM_SHORT}; repeated for the
 * same reset id it changes nothing), strategy's pause-all, and the crash points of {@link ResetCrashScenarioTest}.
 */
final class ResetWorld {

    static final BigDecimal PRICE = new BigDecimal("100");
    static final JsonMapper JSON = JsonMapper.builder().build();

    /** user -> asset -> {available, frozen}. */
    static final Map<String, Map<String, BigDecimal[]>> BALANCES = new ConcurrentHashMap<>();

    static final Map<String, Integer> OPEN_ORDERS = new ConcurrentHashMap<>();
    static final Map<String, JsonNode> ORDERS = new ConcurrentHashMap<>();
    static final Map<String, String> ORDER_STATUS = new ConcurrentHashMap<>();
    /** Every sell request: "user symbol qty key". */
    static final List<String> SELL_CALLS = new CopyOnWriteArrayList<>();

    static final List<String> CANCEL_ALL_CALLS = new CopyOnWriteArrayList<>();
    static final List<String> RESET_CALLS = new CopyOnWriteArrayList<>();
    /** Sells of these users are rejected (REJECTED_LOCAL). */
    static final Set<String> REJECT_SELLS = ConcurrentHashMap.newKeySet();

    static final Set<String> PLATFORM_SHORT = ConcurrentHashMap.newKeySet();
    static final AtomicInteger ORDER_IDS = new AtomicInteger(100);
    /** Users whose pause-all was called (strategy). */
    static final List<String> PAUSE_CALLS = new CopyOnWriteArrayList<>();
    /** Reset ids ledger applied: a repeated reset changes nothing (ledger is idempotent per reset id). */
    static final Set<String> APPLIED_RESETS = ConcurrentHashMap.newKeySet();
    /** Open sells already seen frozen once: they are filled the next time the balances are read. */
    private static final Set<String> SEEN_FROZEN = ConcurrentHashMap.newKeySet();

    /** Where {@link ResetCrashScenarioTest} kills account: when a call arrives, or after the stub did its work. */
    enum CrashPoint {
        CANCEL_ALL_ARRIVED,
        BALANCES_ARRIVED,
        SELL_PLACED,
        LEDGER_RESET_ARRIVED,
        LEDGER_RESET_APPLIED,
        PAUSE_ALL_DONE
    }

    /** The armed crash: the action runs (kills the caller) and the call gets no answer. */
    record Crash(CrashPoint point, Runnable action) {}

    private static volatile @Nullable Crash crash;

    static void arm(CrashPoint point, Runnable action) {
        crash = new Crash(point, action);
    }

    /** True (and the crash done, disarmed) when {@code point} is armed. */
    private static boolean crashes(CrashPoint point, HttpExchange exchange) {
        Crash armed = crash;
        if (armed == null || armed.point() != point) {
            return false;
        }
        crash = null;
        armed.action().run();
        exchange.close();
        return true;
    }

    static final HttpServer SERVER = start();

    private ResetWorld() {}

    /** ledger, order and Keycloak's token endpoint (of {@link LedgerStub}). */
    static void register(DynamicPropertyRegistry registry) {
        String base = "http://127.0.0.1:" + SERVER.getAddress().getPort();
        String keycloak = "http://127.0.0.1:" + LedgerStub.SERVER.getAddress().getPort();
        registry.add("crypto-trading.internal-client.client-secret", () -> "test-secret");
        registry.add("crypto-trading.internal-client.token-uri", () -> keycloak + LedgerStub.TOKEN_PATH);
        registry.add("crypto-trading.internal-client.urls.ledger", () -> base);
        registry.add("crypto-trading.internal-client.urls.order", () -> base);
        registry.add("crypto-trading.internal-client.urls.strategy", () -> base);
    }

    static String baseUrl() {
        return "http://127.0.0.1:" + SERVER.getAddress().getPort();
    }

    static void reset() {
        BALANCES.clear();
        OPEN_ORDERS.clear();
        ORDERS.clear();
        ORDER_STATUS.clear();
        SELL_CALLS.clear();
        CANCEL_ALL_CALLS.clear();
        RESET_CALLS.clear();
        REJECT_SELLS.clear();
        PLATFORM_SHORT.clear();
        PAUSE_CALLS.clear();
        APPLIED_RESETS.clear();
        SEEN_FROZEN.clear();
        crash = null;
    }

    static void balance(String userId, String asset, String available) {
        BALANCES.computeIfAbsent(userId, u -> new ConcurrentHashMap<>())
                .put(asset, new BigDecimal[] {new BigDecimal(available), BigDecimal.ZERO});
    }

    static BigDecimal available(String userId, String asset) {
        BigDecimal[] row = BALANCES.getOrDefault(userId, Map.of()).get(asset);
        return row == null ? BigDecimal.ZERO : row[0];
    }

    private static HttpServer start() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
            server.createContext("/internal/accounts/", ResetWorld::accounts);
            server.createContext("/internal/users/", ResetWorld::users);
            server.createContext("/internal/orders", ResetWorld::order);
            server.start();
            return server;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static synchronized void accounts(HttpExchange exchange) throws IOException {
        String[] parts = exchange.getRequestURI().getPath().split("/", -1);
        String userId = parts[3];
        String action = parts[4];
        Map<String, BigDecimal[]> rows = BALANCES.computeIfAbsent(userId, u -> new ConcurrentHashMap<>());
        switch (action) {
            case "provision" -> {
                rows.putIfAbsent("USD", new BigDecimal[] {new BigDecimal("1000"), BigDecimal.ZERO});
                respond(exchange, 200, """
                        {"userId":"%s","fundingStatus":"FUNDED","newlyFunded":true,"balances":%s}
                        """.formatted(userId, balances(rows)));
            }
            case "balances" -> {
                if (crashes(CrashPoint.BALANCES_ARRIVED, exchange)) {
                    return;
                }
                fillOpenSells(userId);
                respond(exchange, 200, balances(rows));
            }
            case "reset" -> {
                if (crashes(CrashPoint.LEDGER_RESET_ARRIVED, exchange)) {
                    return;
                }
                RESET_CALLS.add(userId);
                String resetId = JSON.readTree(exchange.getRequestBody().readAllBytes())
                        .path("resetId")
                        .asString();
                boolean funded = !PLATFORM_SHORT.contains(userId);
                if (!APPLIED_RESETS.contains(resetId)) {
                    if (rows.values().stream().anyMatch(r -> r[1].signum() > 0)) {
                        respond(exchange, 409, "{\"status\":409,\"code\":\"RESET_NOT_READY\"}");
                        return;
                    }
                    rows.replaceAll((asset, r) -> new BigDecimal[] {BigDecimal.ZERO, BigDecimal.ZERO});
                    if (funded) {
                        rows.put("USD", new BigDecimal[] {new BigDecimal("1000"), BigDecimal.ZERO});
                    }
                    APPLIED_RESETS.add(resetId);
                }
                if (crashes(CrashPoint.LEDGER_RESET_APPLIED, exchange)) {
                    return;
                }
                respond(exchange, 200, """
                        {"userId":"%s","fundingStatus":"%s","balances":%s}
                        """.formatted(
                                userId, funded ? "FUNDED" : "INSUFFICIENT_PLATFORM_FUNDS", balances(rows)));
            }
            default -> respond(exchange, 404, "{}");
        }
    }

    private static synchronized void users(HttpExchange exchange) throws IOException {
        String[] parts = exchange.getRequestURI().getPath().split("/", -1);
        String userId = parts[3];
        if (parts[4].equals("pause-all")) {
            PAUSE_CALLS.add(userId);
            if (crashes(CrashPoint.PAUSE_ALL_DONE, exchange)) {
                return;
            }
            respond(exchange, 200, "{\"paused\":1}");
            return;
        }
        if (crashes(CrashPoint.CANCEL_ALL_ARRIVED, exchange)) {
            return;
        }
        CANCEL_ALL_CALLS.add(userId);
        // Canceled by Alpaca shortly after the request: open on the first call, gone on the next.
        int open = OPEN_ORDERS.getOrDefault(userId, 0);
        OPEN_ORDERS.put(userId, 0);
        respond(exchange, 200, "{\"openOrders\":" + open + ",\"cancelRequested\":" + open + "}");
    }

    private static synchronized void order(HttpExchange exchange) throws IOException {
        JsonNode request = JSON.readTree(exchange.getRequestBody().readAllBytes());
        String userId = request.path("userId").asString();
        String key = request.path("idempotencyKey").asString();
        String symbol = request.path("symbol").asString();
        String asset = symbol.substring(0, symbol.indexOf('/'));
        BigDecimal qty = new BigDecimal(request.path("qty").asString());
        SELL_CALLS.add(userId + " " + symbol + " " + qty.toPlainString() + " " + key);
        JsonNode first = ORDERS.putIfAbsent(key, request);
        String status = ORDER_STATUS.get(key);
        BigDecimal[] row = BALANCES.get(userId).get(asset);
        BigDecimal orderQty =
                first == null ? qty : new BigDecimal(first.path("qty").asString());
        if (first == null) {
            if (REJECT_SELLS.contains(userId)) {
                status = "REJECTED_LOCAL";
            } else {
                status = "FUNDS_FROZEN";
                row[0] = row[0].subtract(orderQty);
                row[1] = row[1].add(orderQty);
            }
        }
        ORDER_STATUS.put(key, status);
        if (first == null && crashes(CrashPoint.SELL_PLACED, exchange)) {
            return;
        }
        boolean finished = !status.equals("FUNDS_FROZEN");
        respond(exchange, 202, """
                {"orderId":%d,"status":"%s","finished":%s,"qty":"%s","filledQty":"%s","rejectReason":%s}
                """.formatted(
                        ORDER_IDS.incrementAndGet(),
                        status,
                        finished,
                        orderQty.toPlainString(),
                        status.equals("FILLED") ? orderQty.toPlainString() : "0",
                        status.equals("REJECTED_LOCAL") ? "\"R03\"" : "null"));
    }

    /**
     * Alpaca fills the user's open sells and ledger settles them: a sell is seen frozen by the first look at the
     * balances after it was placed and filled by the next one.
     */
    private static void fillOpenSells(String userId) {
        ORDERS.forEach((key, request) -> {
            if (request.path("userId").asString().equals(userId)
                    && "FUNDS_FROZEN".equals(ORDER_STATUS.get(key))
                    && !SEEN_FROZEN.add(key)) {
                String symbol = request.path("symbol").asString();
                BigDecimal qty = new BigDecimal(request.path("qty").asString());
                Map<String, BigDecimal[]> rows = BALANCES.get(userId);
                BigDecimal[] row = rows.get(symbol.substring(0, symbol.indexOf('/')));
                row[1] = row[1].subtract(qty);
                BigDecimal[] usd =
                        rows.computeIfAbsent("USD", a -> new BigDecimal[] {BigDecimal.ZERO, BigDecimal.ZERO});
                usd[0] = usd[0].add(qty.multiply(PRICE));
                ORDER_STATUS.put(key, "FILLED");
            }
        });
    }

    private static String balances(Map<String, BigDecimal[]> rows) {
        List<Map<String, String>> list = new ArrayList<>();
        new TreeMap<>(rows)
                .forEach((asset, r) -> list.add(
                        Map.of("asset", asset, "available", r[0].toPlainString(), "frozen", r[1].toPlainString())));
        return JSON.writeValueAsString(list);
    }

    private static void respond(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders()
                .add("Content-Type", status >= 400 ? "application/problem+json" : "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }
}
