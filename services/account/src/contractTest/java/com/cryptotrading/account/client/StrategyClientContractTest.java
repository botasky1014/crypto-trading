package com.cryptotrading.account.client;

import static org.assertj.core.api.Assertions.assertThat;

import com.cryptotrading.common.web.client.InternalHttpClients;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.cloud.contract.stubrunner.junit.StubRunnerExtension;
import org.springframework.cloud.contract.stubrunner.spring.StubRunnerProperties.StubsMode;

/**
 * Consumer side of strategy's contract with account (contracts/account, P7-T09): the real {@link StrategyClient}
 * against the WireMock server Stub Runner starts from strategy's stubs (only the contracts for account).
 */
class StrategyClientContractTest {

    @RegisterExtension
    static final StubRunnerExtension strategy = new StubRunnerExtension()
            .downloadStub("com.cryptotrading", "strategy")
            .stubsMode(StubsMode.CLASSPATH)
            .withStubPerConsumer(true)
            .withConsumerName("account");

    static HttpServer keycloak;
    static StrategyClient client;

    @BeforeAll
    static void setUp() throws IOException, URISyntaxException {
        keycloak = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        keycloak.createContext("/token", exchange -> {
            byte[] body = "{\"access_token\":\"svc\",\"token_type\":\"Bearer\",\"expires_in\":300}"
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        keycloak.start();
        client = new StrategyClient(new InternalHttpClients(
                "svc-account",
                "test-secret",
                "http://127.0.0.1:" + keycloak.getAddress().getPort() + "/token",
                Duration.ofSeconds(2),
                Duration.ofSeconds(5),
                Map.of("strategy", strategy.findStubUrl("strategy").toURI()),
                null));
    }

    @AfterAll
    static void tearDown() {
        keycloak.stop(0);
    }

    @Test
    void pausesTheUsersStrategies() {
        assertThat(client.pauseAll("user-1")).isEqualTo(2);
    }
}
