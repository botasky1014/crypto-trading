package com.cryptotrading.risk.client;

import static org.assertj.core.api.Assertions.assertThat;

import com.cryptotrading.api.ledger.PortfolioSummaryResponse;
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
import java.time.Instant;
import java.time.LocalDate;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.cloud.contract.stubrunner.junit.StubRunnerExtension;
import org.springframework.cloud.contract.stubrunner.spring.StubRunnerProperties.StubsMode;

/**
 * Consumer side of ledger's portfolio summary contracts (contracts/risk, P7-T02): the real
 * {@link LedgerPortfolioClient} with its service token against the WireMock server Stub Runner starts from ledger's
 * stubs (only the contracts for risk). Keycloak's token endpoint is a small local stand-in.
 */
class LedgerPortfolioClientContractTest {

    @RegisterExtension
    static final StubRunnerExtension ledger = new StubRunnerExtension()
            .downloadStub("com.cryptotrading", "ledger")
            .stubsMode(StubsMode.CLASSPATH)
            .withStubPerConsumer(true)
            .withConsumerName("risk");

    static HttpServer keycloak;
    static LedgerPortfolioClient client;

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
        client = new LedgerPortfolioClient(new InternalHttpClients(
                "svc-risk",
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

    @Test
    void theSummaryCarriesEveryFigure() {
        PortfolioSummaryResponse summary = client.summary("user-trader");

        assertThat(summary.userId()).isEqualTo("user-trader");
        assertThat(summary.initialFunds()).isEqualByComparingTo("1000");
        assertThat(summary.equity()).isEqualByComparingTo("950.5");
        assertThat(summary.realizedPnlToday()).isEqualByComparingTo("-120.25");
        assertThat(summary.day()).isEqualTo(LocalDate.parse("2026-12-09"));
        assertThat(summary.asOf()).isEqualTo(Instant.parse("2026-12-09T08:00:00Z"));
        assertThat(summary.assetValues()).containsOnlyKeys("BTC", "USD");
        assertThat(summary.assetValues().get("BTC")).isEqualByComparingTo(new BigDecimal("700.5"));
    }

    @Test
    void aUserWithoutHoldingsGetsZeros() {
        PortfolioSummaryResponse summary = client.summary("user-new");

        assertThat(summary.initialFunds()).isZero();
        assertThat(summary.equity()).isZero();
        assertThat(summary.assetValues()).isEmpty();
    }
}
