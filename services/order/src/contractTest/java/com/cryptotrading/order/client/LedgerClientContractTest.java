package com.cryptotrading.order.client;

import static org.assertj.core.api.Assertions.assertThat;

import com.cryptotrading.common.web.client.InternalHttpClients;
import com.cryptotrading.order.model.dto.FreezeAmount;
import com.cryptotrading.order.model.dto.FreezeResult;
import com.cryptotrading.order.model.dto.FreezeResult.Outcome;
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
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.cloud.contract.stubrunner.junit.StubRunnerExtension;
import org.springframework.cloud.contract.stubrunner.spring.StubRunnerProperties.StubsMode;

/**
 * Consumer side of ledger's freeze contracts (contracts/order, P5-T10): the real {@link LedgerClient} with its
 * service token against the WireMock server Stub Runner starts from ledger's stubs (only the contracts for order).
 * Keycloak's token endpoint is a small local stand-in.
 */
class LedgerClientContractTest {

    @RegisterExtension
    static final StubRunnerExtension ledger = new StubRunnerExtension()
            .downloadStub("com.cryptotrading", "ledger")
            .stubsMode(StubsMode.CLASSPATH)
            .withStubPerConsumer(true)
            .withConsumerName("order");

    static HttpServer keycloak;
    static LedgerClient client;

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
        client = new LedgerClient(new InternalHttpClients(
                "svc-order",
                "test-secret",
                "http://127.0.0.1:" + keycloak.getAddress().getPort() + "/token",
                Duration.ofSeconds(2),
                Duration.ofSeconds(5),
                Map.of("ledger", ledger.findStubUrl("ledger").toURI()),
                null));
    }

    @AfterAll
    static void tearDown() {
        keycloak.stop(0);
    }

    static FreezeAmount usd(String amount) {
        return new FreezeAmount("USD", new BigDecimal(amount));
    }

    @Test
    void aNewFreezeIsFrozen() {
        assertThat(client.freeze(1001, "user-1", usd("42.105"))).isEqualTo(new FreezeResult(Outcome.FROZEN, null));
    }

    @Test
    void aRepeatedFreezeIsFrozenToo() {
        assertThat(client.freeze(1002, "user-1", usd("42.105"))).isEqualTo(new FreezeResult(Outcome.FROZEN, null));
    }

    @Test
    void aShortBalanceIsRefusedWithLedgersCode() {
        assertThat(client.freeze(1003, "user-1", usd("1000000")))
                .isEqualTo(new FreezeResult(Outcome.REFUSED, "INSUFFICIENT_BALANCE"));
    }

    @Test
    void aReleaseSucceeds() {
        assertThat(client.release(2001)).isTrue();
    }

    @Test
    void aReleaseWithoutFreezeCountsAsReleased() {
        assertThat(client.release(2002)).isTrue();
    }

    @Test
    void aRequestOutsideTheContractsIsNotFrozen() {
        // WireMock answers 404 to anything no contract describes: a guard that the tests above really hit stubs.
        assertThat(client.freeze(1001, "user-1", usd("1")).outcome()).isEqualTo(Outcome.REFUSED);
    }
}
