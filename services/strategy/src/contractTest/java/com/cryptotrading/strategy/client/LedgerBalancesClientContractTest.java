package com.cryptotrading.strategy.client;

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
 * Consumer side of ledger's contracts with strategy (contracts/strategy, P7-T09): the real {@link LedgerBalancesClient} with
 * its service token against the WireMock server Stub Runner starts from ledger's stubs (only the contracts for
 * strategy). Keycloak's token endpoint is a small local stand-in.
 */
class LedgerBalancesClientContractTest {

    @RegisterExtension
    static final StubRunnerExtension producer = new StubRunnerExtension()
            .downloadStub("com.cryptotrading", "ledger")
            .stubsMode(StubsMode.CLASSPATH)
            .withStubPerConsumer(true)
            .withConsumerName("strategy");

    static HttpServer keycloak;
    static LedgerBalancesClient client;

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
        client = new LedgerBalancesClient(new InternalHttpClients(
                "svc-strategy",
                "test-secret",
                "http://127.0.0.1:" + keycloak.getAddress().getPort() + "/token",
                Duration.ofSeconds(2),
                Duration.ofSeconds(5),
                Map.of("ledger", producer.findStubUrl("ledger").toURI()),
                null));
    }

    @AfterAll
    static void tearDown() {
        keycloak.stop(0);
    }

    @Test
    void theAvailableCoinOfTheUser() {
        assertThat(client.available("user-1", "BTC")).isEqualByComparingTo("0.0024937");
        assertThat(client.available("user-1", "ETH")).isEqualByComparingTo("0");
    }
}
