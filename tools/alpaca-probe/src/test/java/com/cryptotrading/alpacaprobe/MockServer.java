package com.cryptotrading.alpacaprobe;

import com.cryptotrading.alpacamock.AlpacaMockApplication;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.web.client.RestClient;

/** A real alpaca-mock in the test JVM (random port, no replay); the probe's commands talk to it. */
final class MockServer implements AutoCloseable {

    private final ConfigurableApplicationContext context;
    final int port;
    final RestClient admin;

    MockServer() {
        // Both modules have an application.yml at the classpath root and the probe's would win, so the mock
        // reads none; everything it needs is given here (command line arguments have the highest precedence).
        context = new SpringApplicationBuilder(AlpacaMockApplication.class)
                .run(
                        "--spring.config.name=alpaca-mock-in-probe-tests",
                        "--spring.main.web-application-type=servlet",
                        "--server.port=0",
                        "--mock.websocket-port=-1",
                        "--mock.replay.enabled=false",
                        "--spring.cloud.vault.enabled=false",
                        "--management.health.redis.enabled=false",
                        // The probe's classpath brings Spring Shell, the starter and Redis; the mock needs none.
                        "--spring.autoconfigure.exclude="
                                + "org.springframework.shell.core.autoconfigure.SpringShellAutoConfiguration,"
                                + "com.cryptotrading.alpaca.config.AlpacaAutoConfiguration,"
                                + "com.cryptotrading.alpaca.config.AlpacaRateLimiterAutoConfiguration,"
                                + "org.springframework.boot.data.redis.autoconfigure.DataRedisAutoConfiguration");
        // Published by the embedded web server; the mock's web classes are not on this module's test classpath.
        port = context.getEnvironment().getRequiredProperty("local.server.port", Integer.class);
        admin = RestClient.create("http://localhost:" + port);
    }

    /** Arguments that point the probe (target mock) at this server instead of localhost:8099 / 8098. */
    String[] probeArgs(String... more) {
        String http = "http://localhost:" + port;
        String ws = "ws://localhost:" + port;
        String[] base = {
            "--target=mock",
            "--alpaca.trading-url=" + http,
            "--alpaca.data-url=" + http,
            "--alpaca.market-data-stream-url=" + ws + "/v1beta3/crypto/us",
            "--alpaca.trade-updates-stream-url=" + ws + "/stream",
            "--alpaca.resilience.retry.max-attempts=1",
            "--spring.shell.interactive.enabled=false"
        };
        String[] all = new String[base.length + more.length];
        System.arraycopy(base, 0, all, 0, base.length);
        System.arraycopy(more, 0, all, base.length, more.length);
        return all;
    }

    void post(String path, String json) {
        admin.post().uri(path).body(json).retrieve().toBodilessEntity();
    }

    @Override
    public void close() {
        context.close();
    }
}
