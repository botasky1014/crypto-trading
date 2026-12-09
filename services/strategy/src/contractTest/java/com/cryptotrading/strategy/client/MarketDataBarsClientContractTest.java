package com.cryptotrading.strategy.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.cryptotrading.common.web.client.InternalHttpClients;
import com.cryptotrading.strategy.model.dto.BarData;
import com.cryptotrading.strategy.model.enums.BarTimeframe;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.cloud.contract.stubrunner.junit.StubRunnerExtension;
import org.springframework.cloud.contract.stubrunner.spring.StubRunnerProperties.StubsMode;
import org.springframework.web.client.HttpClientErrorException;

/**
 * Consumer side of market-data's bar history contracts (contracts/strategy, P7-T05): the real
 * {@link MarketDataBarsClient} with its service token against the WireMock server Stub Runner starts from
 * market-data's stubs (only the contracts for strategy). Keycloak's token endpoint is a small local stand-in. The
 * clock is right after the stubbed bars, so the catch-up is one request without {@code to}.
 */
class MarketDataBarsClientContractTest {

    @RegisterExtension
    static final StubRunnerExtension marketData = new StubRunnerExtension()
            .downloadStub("com.cryptotrading", "market-data")
            .stubsMode(StubsMode.CLASSPATH)
            .withStubPerConsumer(true)
            .withConsumerName("strategy");

    static final Instant NOW = Instant.parse("2026-12-09T08:07:00Z");

    static HttpServer keycloak;
    static MarketDataBarsClient client;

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
        client = new MarketDataBarsClient(
                new InternalHttpClients(
                        "svc-strategy",
                        "test-secret",
                        "http://127.0.0.1:" + keycloak.getAddress().getPort() + "/token",
                        Duration.ofSeconds(2),
                        Duration.ofSeconds(5),
                        Map.of(
                                "market-data",
                                marketData.findStubUrl("market-data").toURI()),
                        null),
                Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @AfterAll
    static void tearDown() {
        keycloak.stop(0);
    }

    @Test
    void theBarsSinceTheSnapshotComeOldestFirst() {
        List<BarData> bars = client.since("BTC/USD", BarTimeframe.M5, Instant.parse("2026-12-09T08:00:00Z"));

        assertThat(bars)
                .extracting(BarData::start)
                .containsExactly(Instant.parse("2026-12-09T08:00:00Z"), Instant.parse("2026-12-09T08:05:00Z"));
        BarData first = bars.getFirst();
        assertThat(first.symbol()).isEqualTo("BTC/USD");
        assertThat(first.timeframe()).isEqualTo(BarTimeframe.M5);
        assertThat(first.open()).isEqualByComparingTo("90000.5");
        assertThat(first.high()).isEqualByComparingTo("90100");
        assertThat(first.low()).isEqualByComparingTo("89950");
        assertThat(first.close()).isEqualByComparingTo("90050.25");
        assertThat(first.volume()).isEqualByComparingTo("1.25");
        assertThat(bars.getLast().close()).isEqualByComparingTo("90010");
    }

    @Test
    void anUnknownPairIsNotFound() {
        assertThatThrownBy(() -> client.latest("DOGE/USD", BarTimeframe.M5, 1500))
                .isInstanceOf(HttpClientErrorException.NotFound.class);
    }
}
