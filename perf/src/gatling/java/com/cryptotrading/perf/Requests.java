package com.cryptotrading.perf;

import static io.gatling.javaapi.core.CoreDsl.doIf;
import static io.gatling.javaapi.core.CoreDsl.exec;
import static io.gatling.javaapi.core.CoreDsl.jsonPath;
import static io.gatling.javaapi.http.HttpDsl.http;

import io.gatling.javaapi.core.ChainBuilder;
import io.gatling.javaapi.http.HttpProtocolBuilder;
import io.gatling.javaapi.http.HttpRequestActionBuilder;

/** Pieces shared by the simulations: the HTTP protocol, signing in and requests with the user's token. */
final class Requests {

    /** Access tokens live 5 minutes (realm accessTokenLifespan); a virtual user signs in again after 4. */
    private static final long TOKEN_REFRESH_MILLIS = 240_000;

    static final HttpProtocolBuilder PROTOCOL = http.baseUrl(PerfConfig.BASE_URL)
            .wsBaseUrl(PerfConfig.WS_BASE_URL)
            .acceptHeader("application/json")
            .contentTypeHeader("application/json")
            .userAgentHeader("crypto-trading-perf");

    /**
     * Renews the session's {@code token} with its {@code refresh} token (client web, see {@link PerfUsers#signIn}) when it
     * is close to expiry; {@code tokenAt} is when the current one was issued.
     */
    static final ChainBuilder FRESH_TOKEN = doIf(session ->
                    System.currentTimeMillis() - session.getLong("tokenAt") > TOKEN_REFRESH_MILLIS)
            .then(exec(http("refresh token")
                            .post(PerfConfig.TOKEN_URL)
                            .asFormUrlEncoded()
                            .formParam("grant_type", "refresh_token")
                            .formParam("client_id", "web")
                            .formParam("refresh_token", "#{refresh}")
                            .check(jsonPath("$.access_token").saveAs("token"))
                            .check(jsonPath("$.refresh_token").saveAs("refresh")))
                    .exec(session -> session.set("tokenAt", System.currentTimeMillis())));

    /** Feeder records for the users: username, token, refresh, tokenAt (signed in now, through the client web). */
    static java.util.List<java.util.Map<String, Object>> signedIn(java.util.List<String> usernames) {
        java.util.List<PerfUsers.Tokens> tokens = PerfUsers.signIn(usernames);
        long now = System.currentTimeMillis();
        java.util.List<java.util.Map<String, Object>> records = new java.util.ArrayList<>();
        for (int i = 0; i < usernames.size(); i++) {
            records.add(java.util.Map.of(
                    "username", usernames.get(i),
                    "token", tokens.get(i).access(),
                    "refresh", tokens.get(i).refresh(),
                    "tokenAt", now));
        }
        return records;
    }

    private Requests() {}

    static HttpRequestActionBuilder get(String name, String path) {
        return http(name).get(path).header("Authorization", "Bearer #{token}");
    }

    static HttpRequestActionBuilder post(String name, String path) {
        return http(name).post(path).header("Authorization", "Bearer #{token}");
    }

    static HttpRequestActionBuilder delete(String name, String path) {
        return http(name).delete(path).header("Authorization", "Bearer #{token}");
    }

    /** A market buy by USD amount, with a new idempotency key each time. */
    /** A market sell of {@code PerfConfig.SELL_QTY} BTC/USD. */
    static HttpRequestActionBuilder marketSell(String name) {
        return post(name, "/api/orders")
                .header("Idempotency-Key", "#{randomUuid()}")
                .body(io.gatling.javaapi.core.CoreDsl.StringBody("""
                        {"symbol":"BTC/USD","side":"SELL","type":"MARKET","tif":"IOC","qty":"%s"}""".formatted(PerfConfig.SELL_QTY)));
    }

    static HttpRequestActionBuilder marketBuy(String name) {
        return post(name, "/api/orders")
                .header("Idempotency-Key", "#{randomUuid()}")
                .body(io.gatling.javaapi.core.CoreDsl.StringBody("""
                        {"symbol":"BTC/USD","side":"BUY","type":"MARKET","tif":"IOC","notional":"%s"}""".formatted(PerfConfig.ORDER_NOTIONAL)));
    }
}
