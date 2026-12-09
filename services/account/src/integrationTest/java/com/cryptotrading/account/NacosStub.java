package com.cryptotrading.account;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.test.context.DynamicPropertyRegistry;
import tools.jackson.databind.json.JsonMapper;

/**
 * Stand-in for the parts of the Nacos 3 API that account's config-admin client uses: login, read and
 * compare-and-set write of {@code /v3/admin/cs/config} (header {@code casMd5}, code 20005 on a mismatch, 20004 for a
 * missing config), with the answers the real server gave (tested 2026-12-09). Only the user {@value #USER} with
 * password {@value #PASSWORD} logs in; its token must come with every config call.
 */
final class NacosStub {

    static final String USER = "config-admin";
    static final String PASSWORD = "test-password";
    static final String TOKEN = "nacos-token";

    static final Map<String, String> CONFIGS = new ConcurrentHashMap<>();
    static final AtomicInteger LOGINS = new AtomicInteger();
    static final AtomicInteger WRITES = new AtomicInteger();
    static volatile boolean down;

    static final HttpServer SERVER = start();

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private NacosStub() {}

    static void register(DynamicPropertyRegistry registry) {
        registry.add(
                "account.config-admin.server-addr",
                () -> "127.0.0.1:" + SERVER.getAddress().getPort());
        registry.add("account.config-admin.password", () -> PASSWORD);
    }

    static void reset() {
        CONFIGS.clear();
        WRITES.set(0);
        down = false;
    }

    static String md5(String content) {
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("MD5").digest(content.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static HttpServer start() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
            server.createContext("/nacos/v3/auth/user/login", NacosStub::login);
            server.createContext("/nacos/v3/admin/cs/config", NacosStub::config);
            server.start();
            return server;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void login(HttpExchange exchange) throws IOException {
        Map<String, String> form = form(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
        if (!USER.equals(form.get("username")) || !PASSWORD.equals(form.get("password"))) {
            respond(exchange, 403, "unknown user!");
            return;
        }
        LOGINS.incrementAndGet();
        respond(exchange, 200, JSON.writeValueAsString(Map.of("accessToken", TOKEN, "tokenTtl", 18000)));
    }

    private static void config(HttpExchange exchange) throws IOException {
        if (down) {
            respond(exchange, 500, "{\"code\":30000,\"message\":\"server error\"}");
            return;
        }
        Map<String, String> query = form(exchange.getRequestURI().getRawQuery());
        if (!TOKEN.equals(query.get("accessToken"))) {
            respond(exchange, 403, "{\"code\":403,\"message\":\"no permission\"}");
            return;
        }
        if (exchange.getRequestMethod().equals("GET")) {
            String content = CONFIGS.get(query.get("dataId"));
            if (content == null) {
                respond(exchange, 404, result(20004, "resource not found", "Config not exist"));
                return;
            }
            Map<String, Object> data = new HashMap<>();
            data.put("dataId", query.get("dataId"));
            data.put("content", content);
            data.put("md5", md5(content));
            data.put("modifyTime", "1796653072161");
            respond(exchange, 200, result(0, "success", data));
            return;
        }
        Map<String, String> form = form(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
        String dataId = form.get("dataId");
        String cas = exchange.getRequestHeaders().getFirst("casMd5");
        synchronized (CONFIGS) {
            String stored = CONFIGS.get(dataId);
            if (cas != null && (stored == null || !md5(stored).equals(cas))) {
                respond(exchange, 409, result(20005, "resource conflict", "Cas publish fail"));
                return;
            }
            CONFIGS.put(dataId, form.get("content"));
        }
        WRITES.incrementAndGet();
        respond(exchange, 200, result(0, "success", true));
    }

    private static String result(int code, String message, Object data) {
        return JSON.writeValueAsString(Map.of("code", code, "message", message, "data", data));
    }

    private static Map<String, String> form(String encoded) {
        Map<String, String> values = new HashMap<>();
        if (encoded == null || encoded.isEmpty()) {
            return values;
        }
        for (String pair : encoded.split("&", -1)) {
            int eq = pair.indexOf('=');
            values.put(
                    URLDecoder.decode(pair.substring(0, eq), StandardCharsets.UTF_8),
                    URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8));
        }
        return values;
    }

    private static void respond(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }
}
