package com.cryptotrading.order;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.springframework.test.context.DynamicPropertyRegistry;

/**
 * alpaca-mock as its own process (the executable jar from Gradle, system property {@code alpaca-mock.jar}), one for
 * the test JVM, stopped at exit. Its REST API and admin endpoints (reset, faults) are on one free port, the WebSocket
 * streams on another; only tests that call {@link #registerTradeUpdates} connect to the trade updates stream. No
 * market data replay: the order books are only what the tests set ({@code /admin/orderbooks}). A held-back trade
 * update (fault {@code reorder_rate}) waits up to 30 s for the next one, so a test decides when it is released.
 * Output goes to {@code build/alpaca-mock-it.log}.
 */
final class AlpacaMockProcess {

    private static final HttpClient HTTP =
            HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
    /** Environment variables passed on; the rest (secrets, ALPACA_TARGET, ...) would change the configuration. */
    private static final Set<String> KEPT_ENVIRONMENT = Set.of("PATH", "HOME", "TMPDIR", "LANG", "USER");

    static final int PORT = freePort();
    static final int STREAM_PORT = freePort();
    private static final Process PROCESS = start();

    private AlpacaMockProcess() {}

    /** Points the Alpaca starter at the mock (fake key: the mock accepts any). */
    static void register(DynamicPropertyRegistry registry) {
        if (!PROCESS.isAlive()) {
            throw new IllegalStateException("alpaca-mock is not running, see build/alpaca-mock-it.log");
        }
        registry.add("alpaca.key-id", () -> "test-key");
        registry.add("alpaca.secret-key", () -> "test-secret");
        registry.add("alpaca.trading-url", () -> url(""));
        registry.add("alpaca.data-url", () -> url(""));
        registry.add("alpaca.market-data-stream-url", () -> "ws://localhost:1/v1beta3/crypto/us");
        registry.add("alpaca.trade-updates-stream-url", () -> "ws://localhost:1/stream");
    }

    /** Also points the trade updates stream at the mock (the leader connects to it). */
    static void registerTradeUpdates(DynamicPropertyRegistry registry) {
        register(registry);
        registry.add("alpaca.trade-updates-stream-url", () -> "ws://localhost:" + STREAM_PORT + "/stream");
    }

    static String url(String path) {
        return "http://localhost:" + PORT + path;
    }

    /** POST with a JSON body to an admin endpoint, e.g. {@code /admin/faults}. */
    static void post(String path, String json) {
        send(HttpRequest.newBuilder(URI.create(url(path)))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json))
                .build());
    }

    /** GET of a mock endpoint; the body. */
    static String get(String path) {
        return send(HttpRequest.newBuilder(URI.create(url(path))).GET().build());
    }

    /** Back to the initial account, no orders, no faults. */
    static void reset() {
        post("/admin/reset", "{}");
    }

    private static String send(HttpRequest request) {
        try {
            HttpResponse<String> response = HTTP.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() >= 300) {
                throw new IllegalStateException(request.uri() + " answered " + response.statusCode());
            }
            return response.body();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private static Process start() {
        String jar = Objects.requireNonNull(System.getProperty("alpaca-mock.jar"), "system property alpaca-mock.jar");
        List<String> command = new ArrayList<>();
        command.add(ProcessHandle.current().info().command().orElse("java"));
        command.addAll(List.of("-Xmx256m", "-XX:+UseSerialGC", "-Xss512k", "-jar", jar));
        command.addAll(List.of(
                "--server.port=" + PORT,
                "--mock.websocket-port=" + STREAM_PORT,
                "--mock.replay.enabled=false",
                "--mock.streams.reorder-max-hold=30s",
                "--spring.main.banner-mode=off"));
        try {
            Path log = Files.createDirectories(Path.of("build")).resolve("alpaca-mock-it.log");
            ProcessBuilder builder =
                    new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(log.toFile());
            builder.environment().keySet().removeIf(key -> !KEPT_ENVIRONMENT.contains(key));
            Process process = builder.start();
            Runtime.getRuntime().addShutdownHook(new Thread(process::destroy));
            awaitHealthy(process, log);
            return process;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static void awaitHealthy(Process process, Path log) {
        Instant deadline = Instant.now().plusSeconds(60);
        while (Instant.now().isBefore(deadline)) {
            if (!process.isAlive()) {
                throw new IllegalStateException("alpaca-mock ended with " + process.exitValue() + ", see " + log);
            }
            try {
                HttpResponse<Void> response = HTTP.send(
                        HttpRequest.newBuilder(URI.create(url("/actuator/health")))
                                .timeout(Duration.ofSeconds(2))
                                .build(),
                        HttpResponse.BodyHandlers.discarding());
                if (response.statusCode() == 200) {
                    return;
                }
            } catch (IOException e) {
                // Not up yet.
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            }
            try {
                Thread.sleep(300);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            }
        }
        throw new IllegalStateException("alpaca-mock did not start within 60 s, see " + log);
    }

    private static int freePort() {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
