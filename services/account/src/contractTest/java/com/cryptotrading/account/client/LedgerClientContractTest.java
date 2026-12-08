package com.cryptotrading.account.client;

import static org.assertj.core.api.Assertions.assertThat;

import com.cryptotrading.api.ledger.BalanceResponse;
import com.cryptotrading.api.ledger.FundingStatus;
import com.cryptotrading.api.ledger.ProvisionResponse;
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
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.cloud.contract.stubrunner.junit.StubRunnerExtension;
import org.springframework.cloud.contract.stubrunner.spring.StubRunnerProperties.StubsMode;

/**
 * Consumer side of ledger's provision contracts (contracts/account, P5-T10): the real {@link LedgerClient} against
 * the WireMock server Stub Runner starts from ledger's stubs (only the contracts for account).
 */
class LedgerClientContractTest {

    @RegisterExtension
    static final StubRunnerExtension ledger = new StubRunnerExtension()
            .downloadStub("com.cryptotrading", "ledger")
            .stubsMode(StubsMode.CLASSPATH)
            .withStubPerConsumer(true)
            .withConsumerName("account");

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
                "svc-account",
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
    void aFundedAccount() {
        ProvisionResponse response = client.provision("user-funded");

        assertThat(response.userId()).isEqualTo("user-funded");
        assertThat(response.fundingStatus()).isEqualTo(FundingStatus.FUNDED);
        assertThat(response.newlyFunded()).isTrue();
        assertThat(response.balances()).singleElement().satisfies(usd -> {
            assertThat(usd.asset()).isEqualTo("USD");
            assertThat(usd.available()).isEqualByComparingTo("1000");
            assertThat(usd.frozen()).isEqualByComparingTo(BigDecimal.ZERO);
        });
    }

    @Test
    void anAccountWaitingForPlatformFunds() {
        ProvisionResponse response = client.provision("user-short");

        assertThat(response.fundingStatus()).isEqualTo(FundingStatus.INSUFFICIENT_PLATFORM_FUNDS);
        assertThat(response.newlyFunded()).isFalse();
        assertThat(response.balances()).extracting(BalanceResponse::asset).containsExactly("USD");
    }
}
