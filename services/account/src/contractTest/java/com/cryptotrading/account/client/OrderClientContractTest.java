package com.cryptotrading.account.client;

import static org.assertj.core.api.Assertions.assertThat;

import com.cryptotrading.api.order.CancelAllResponse;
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
 * Consumer side of order's contracts with account (contracts/account, P6-T07): the real {@link OrderClient} against
 * the WireMock server Stub Runner starts from order's stubs (only the contracts for account).
 */
class OrderClientContractTest {

    @RegisterExtension
    static final StubRunnerExtension order = new StubRunnerExtension()
            .downloadStub("com.cryptotrading", "order")
            .stubsMode(StubsMode.CLASSPATH)
            .withStubPerConsumer(true)
            .withConsumerName("account");

    static HttpServer keycloak;
    static OrderClient client;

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
        client = new OrderClient(new InternalHttpClients(
                "svc-account",
                "test-secret",
                "http://127.0.0.1:" + keycloak.getAddress().getPort() + "/token",
                Duration.ofSeconds(2),
                Duration.ofSeconds(5),
                Map.of("order", order.findStubUrl("order").toURI()),
                null));
    }

    @AfterAll
    static void tearDown() {
        keycloak.stop(0);
    }

    @Test
    void aResetSell() {
        SystemOrderResponse response = client.resetSell(
                "user-1", UUID.fromString("5b0d3c8e-2f4a-3b6c-9d1e-7a8b9c0d1e2f"), "BTC/USD", new BigDecimal("0.5"));

        assertThat(response.orderId()).isEqualTo(2001);
        assertThat(response.status()).isEqualTo("FILLED");
        assertThat(response.finished()).isTrue();
        assertThat(response.filledQty()).isEqualByComparingTo("0.5");
        assertThat(response.rejectReason()).isNull();
    }

    @Test
    void cancelAll() {
        CancelAllResponse response = client.cancelAll("user-1");

        assertThat(response.openOrders()).isEqualTo(2);
        assertThat(response.cancelRequested()).isEqualTo(2);
    }
}
