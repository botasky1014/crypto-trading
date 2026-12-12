package com.cryptotrading.perf;

import java.time.Duration;

/**
 * Settings of the load tests, from environment variables (the Gradle task adds the repository's .env.local).
 *
 * <p>Sizes default to what proves the scaling mechanism on the local k3d cluster (design.md 10.4 "local replicas"); the
 * EC2 environment raises them with the same variables.
 */
final class PerfConfig {

    /** Entry point of the cluster (P9-T06): gateway paths, Keycloak under /auth. */
    static final String BASE_URL = env("PERF_BASE_URL", "https://localhost:8443");

    static final String WS_BASE_URL = BASE_URL.replaceFirst("^http", "ws");

    static final String KEYCLOAK_URL = env("PERF_KEYCLOAK_URL", BASE_URL + "/auth");

    static final String REALM = "crypto-trading";

    /** Password grant of the built-in client admin-cli (user decision, 2026-12-12): no client of our own in the realm. */
    static final String TOKEN_URL = KEYCLOAK_URL + "/realms/" + REALM + "/protocol/openid-connect/token";

    static final String USER_PASSWORD = required("PERF_USER_PASSWORD");

    /** Traders perf-001 ... perf-NNN: each one is a user of its own (the gateway limits 20 requests/s per user). */
    static final int TRADERS = intEnv("PERF_TRADERS", 60);

    static final Duration RAMP = Duration.ofSeconds(intEnv("PERF_RAMP_SECONDS", 60));

    static final Duration DURATION = Duration.ofSeconds(intEnv("PERF_DURATION_SECONDS", 600));

    /** One round of a trader (six queries) at most this often. */
    static final Duration PACE = Duration.ofMillis(intEnv("PERF_PACE_MS", 600));

    /** A trader places a market buy every this many rounds. */
    static final int ORDER_EVERY = intEnv("PERF_ORDER_EVERY", 15);

    /** USD of each market buy (Alpaca rejects buys under 10 USD). */
    static final String ORDER_NOTIONAL = env("PERF_ORDER_NOTIONAL", "11");

    /**
     * BTC of each market sell (sells are by quantity). Traders alternate buys and sells: buying only, a trader's BTC
     * reaches 80% of their assets within minutes and risk R07 rejects every further buy. The default is about the buy
     * notional at the alpaca-mock replay price (about 45,000 USD); keep it above the asset's minimum order size.
     */
    static final String SELL_QTY = env("PERF_SELL_QTY", "0.00025");

    /** Running MA_CROSS instances per trader (at most strategy.max-running-per-user, 5); 0 for none. */
    static final int STRATEGIES_PER_TRADER = intEnv("PERF_STRATEGIES_PER_TRADER", 5);

    /** Orders per second of the user perf-greedy, who uses up their quota (key scenario 12); 0 for none. */
    static final double GREEDY_ORDERS_PER_SECOND = Double.parseDouble(env("PERF_GREEDY_ORDERS_PER_SECOND", "2"));

    /** Browser WebSocket connections (market-data scales on 2000 per replica). */
    static final int WS_CONNECTIONS = intEnv("PERF_WS_CONNECTIONS", 4500);

    static final Duration WS_RAMP = Duration.ofSeconds(intEnv("PERF_WS_RAMP_SECONDS", 120));

    static final Duration WS_HOLD = Duration.ofSeconds(intEnv("PERF_WS_HOLD_SECONDS", 480));

    /** Keycloak's admin (master realm) creates the test users. */
    static final String KEYCLOAK_ADMIN_USER = env("KEYCLOAK_ADMIN_USER", "kc-admin");

    static final String KEYCLOAK_ADMIN_PASSWORD = required("KEYCLOAK_ADMIN_PASSWORD");

    static final String GREEDY_USER = "perf-greedy";

    private PerfConfig() {}

    static String trader(int index) {
        return "perf-%03d".formatted(index);
    }

    private static String env(String key, String fallback) {
        String value = System.getenv(key);
        return value == null || value.isBlank() ? fallback : value;
    }

    private static int intEnv(String key, int fallback) {
        return Integer.parseInt(env(key, Integer.toString(fallback)));
    }

    private static String required(String key) {
        String value = System.getenv(key);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(key + " is not set (environment or .env.local)");
        }
        return value;
    }
}
