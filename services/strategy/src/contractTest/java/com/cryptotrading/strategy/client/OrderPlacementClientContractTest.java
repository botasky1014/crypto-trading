package com.cryptotrading.strategy.client;

import static org.assertj.core.api.Assertions.assertThat;

import com.cryptotrading.api.order.SystemOrderRequest;
import com.cryptotrading.api.order.SystemOrderResponse;
import com.cryptotrading.common.web.client.InternalHttpClients;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.cloud.contract.stubrunner.junit.StubRunnerExtension;
import org.springframework.cloud.contract.stubrunner.spring.StubRunnerProperties.StubsMode;

/**
 * Consumer side of order's contracts with strategy (contracts/strategy, P7-T09): the real {@link OrderPlacementClient} with
 * its service token against the WireMock server Stub Runner starts from order's stubs (only the contracts for
 * strategy). Keycloak's token endpoint is a small local stand-in.
 */
class OrderPlacementClientContractTest {

    @RegisterExtension
    static final StubRunnerExtension producer = new StubRunnerExtension()
            .downloadStub("com.cryptotrading", "order")
            .stubsMode(StubsMode.CLASSPATH)
            .withStubPerConsumer(true)
            .withConsumerName("strategy");

    static HttpServer keycloak;
    static OrderPlacementClient client;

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
        client = new OrderPlacementClient(new InternalHttpClients(
                "svc-strategy",
                "test-secret",
                "http://127.0.0.1:" + keycloak.getAddress().getPort() + "/token",
                Duration.ofSeconds(2),
                Duration.ofSeconds(5),
                Map.of("order", producer.findStubUrl("order").toURI()),
                null));
    }

    @AfterAll
    static void tearDown() {
        keycloak.stop(0);
    }

    @Test
    void aSignalsOrderIsPlacedWithTheSignalIdAsKey() {
        SystemOrderResponse order = client.place(new SystemOrderRequest(
                "user-1",
                UUID.fromString("7c1e4d2a-9b3f-3a5c-8d6e-1f2a3b4c5d6e"),
                "STRATEGY",
                "BTC/USD",
                "BUY",
                "MARKET",
                "IOC",
                null,
                new BigDecimal("25"),
                null));

        assertThat(order.orderId()).isEqualTo(3001);
        assertThat(order.status()).isEqualTo("FUNDS_FROZEN");
        assertThat(order.finished()).isFalse();
        assertThat(order.filledQty()).isEqualByComparingTo("0");
        assertThat(order.rejectReason()).isNull();
    }

    @Test
    void aPausedGridsOrderIsCanceled() {
        SystemOrderResponse order = client.cancel("user-1", 3002);

        assertThat(order.orderId()).isEqualTo(3002);
        assertThat(order.status()).isEqualTo("CANCEL_REQUESTED");
        assertThat(order.finished()).isFalse();
    }
}
