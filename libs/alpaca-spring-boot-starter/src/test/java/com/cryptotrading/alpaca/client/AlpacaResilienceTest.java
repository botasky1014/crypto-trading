package com.cryptotrading.alpaca.client;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.delete;
import static com.github.tomakehurst.wiremock.client.WireMock.deleteRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.stubbing.Scenario.STARTED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import com.cryptotrading.alpaca.error.AlpacaCircuitOpenException;
import com.cryptotrading.alpaca.error.AlpacaNotFoundException;
import com.cryptotrading.alpaca.error.AlpacaRateLimitedException;
import com.cryptotrading.alpaca.error.AlpacaRejectedException;
import com.cryptotrading.alpaca.error.AlpacaUnavailableException;
import com.cryptotrading.alpaca.model.Symbol;
import com.cryptotrading.alpaca.model.trading.OrderSide;
import com.cryptotrading.alpaca.model.trading.OrderType;
import com.cryptotrading.alpaca.model.trading.PlaceOrderRequest;
import com.cryptotrading.alpaca.model.trading.TimeInForce;
import com.github.tomakehurst.wiremock.client.MappingBuilder;
import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import com.github.tomakehurst.wiremock.matching.RequestPatternBuilder;
import io.micrometer.core.instrument.Gauge;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Retry, timeouts, circuit breaker and bulkhead around the Alpaca clients (P2-T05). */
class AlpacaResilienceTest extends AlpacaApiTestSupport {

    private static final UUID ORDER_ID = UUID.fromString("61e69015-8549-4bfd-b9c3-01e75843f47d");
    private static final String CLIENT_ORDER_ID = "ct-0b1f6a2e-3c4d-4e5f-8a9b-0c1d2e3f4a5b";
    private static final String QUOTES = "/v1beta3/crypto/us/latest/quotes";

    @BeforeEach
    void defaults() {
        properties.getResilience().getRetry().setMaxAttempts(3);
        properties.getResilience().getRetry().setInitialInterval(Duration.ofMillis(20));
    }

    private AlpacaTradingApi trading() {
        return AlpacaClientFactory.trading(properties, observations, null, meters);
    }

    private AlpacaMarketDataApi marketData() {
        return AlpacaClientFactory.marketData(properties, observations, null, meters);
    }

    // ---- retry: queries and cancels ----

    @Test
    void queryIsRetriedAfterServerErrors() {
        sequence(
                () -> get("/v2/account"),
                aResponse().withStatus(503),
                aResponse().withStatus(502),
                okJson(sample("account.json")));

        assertThat(trading().getAccount().status()).isEqualTo("ACTIVE");

        assertRequests(getRequestedFor(urlEqualTo("/v2/account")), 3);
    }

    @Test
    void queryGivesUpAfterThreeAttempts() {
        ALPACA.stubFor(get("/v2/account").willReturn(aResponse().withStatus(500)));

        assertThatThrownBy(() -> trading().getAccount()).isInstanceOf(AlpacaUnavailableException.class);

        assertRequests(getRequestedFor(urlEqualTo("/v2/account")), 3);
    }

    @Test
    void retriesBackOffExponentially() {
        properties.getResilience().getRetry().setInitialInterval(Duration.ofMillis(200));
        ALPACA.stubFor(get("/v2/account").willReturn(aResponse().withStatus(500)));

        long start = System.nanoTime();
        assertThatThrownBy(() -> trading().getAccount()).isInstanceOf(AlpacaUnavailableException.class);
        long elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);

        // Waits of 200 ms and 400 ms, each randomized by +-50%: at least 100 + 200 ms, at most 300 + 600 ms.
        assertThat(elapsedMillis).isBetween(300L, 2_000L);
    }

    @Test
    void queryIsRetriedAfter429() {
        sequence(() -> get("/v2/positions"), aResponse().withStatus(429), okJson(sample("positions.json")));

        assertThat(trading().listPositions()).hasSize(1);

        assertRequests(getRequestedFor(urlEqualTo("/v2/positions")), 2);
    }

    @Test
    void rejectionsAreNotRetried() {
        ALPACA.stubFor(get("/v2/orders/" + ORDER_ID).willReturn(aResponse().withStatus(404)));

        assertThatThrownBy(() -> trading().getOrder(ORDER_ID)).isInstanceOf(AlpacaNotFoundException.class);

        assertRequests(getRequestedFor(urlEqualTo("/v2/orders/" + ORDER_ID)), 1);
    }

    @Test
    void cancelIsIdempotentAndRetried() {
        sequence(
                () -> delete("/v2/orders/" + ORDER_ID),
                aResponse().withStatus(503),
                aResponse().withStatus(204));

        trading().cancelOrder(ORDER_ID);

        assertRequests(deleteRequestedFor(urlEqualTo("/v2/orders/" + ORDER_ID)), 2);
    }

    @Test
    void marketDataQueryIsRetried() {
        sequence(() -> get(urlPathEqualTo(QUOTES)), aResponse().withStatus(503), okJson(sample("quotes.json")));

        assertThat(marketData().getLatestQuotes("BTC/USD").quotes()).containsKey("BTC/USD");

        assertRequests(getRequestedFor(urlPathEqualTo(QUOTES)), 2);
    }

    // ---- retry: orders ----

    @Test
    void orderWithClientOrderIdIsRetriedAfter429() {
        sequence(
                () -> post("/v2/orders"),
                aResponse().withStatus(429),
                aResponse().withStatus(429),
                okJson(sample("order-limit-eth-usd.json")));

        assertThat(trading().placeOrder(order(CLIENT_ORDER_ID)).id()).isEqualTo(ORDER_ID);

        assertRequests(postRequestedFor(urlEqualTo("/v2/orders")), 3);
    }

    @Test
    void orderWithoutClientOrderIdIsNeverRetried() {
        ALPACA.stubFor(post("/v2/orders").willReturn(aResponse().withStatus(429)));

        assertThatThrownBy(() -> trading().placeOrder(order(null))).isInstanceOf(AlpacaRateLimitedException.class);

        assertRequests(postRequestedFor(urlEqualTo("/v2/orders")), 1);
    }

    /** The order may exist: the caller marks it UNKNOWN and looks it up (design.md 5.3.4). */
    @Test
    void orderIsNotRetriedWhenItsOutcomeIsUnknown() {
        ALPACA.stubFor(post("/v2/orders").willReturn(aResponse().withStatus(503)));

        assertThatThrownBy(() -> trading().placeOrder(order(CLIENT_ORDER_ID)))
                .isInstanceOf(AlpacaUnavailableException.class);

        assertRequests(postRequestedFor(urlEqualTo("/v2/orders")), 1);
    }

    @Test
    void orderIsNotRetriedAfterATimeout() {
        properties.getTimeouts().setOrder(Duration.ofMillis(300));
        ALPACA.stubFor(post("/v2/orders")
                .willReturn(okJson(sample("order-limit-eth-usd.json")).withFixedDelay(800)));

        assertThatThrownBy(() -> trading().placeOrder(order(CLIENT_ORDER_ID)))
                .isInstanceOf(AlpacaUnavailableException.class);

        assertRequests(postRequestedFor(urlEqualTo("/v2/orders")), 1);
    }

    @Test
    void rejectedOrderIsNotRetried() {
        ALPACA.stubFor(post("/v2/orders")
                .willReturn(aResponse().withStatus(422).withBody(sample("error-422-limit-price.json"))));

        assertThatThrownBy(() -> trading().placeOrder(order(CLIENT_ORDER_ID)))
                .isInstanceOf(AlpacaRejectedException.class);

        assertRequests(postRequestedFor(urlEqualTo("/v2/orders")), 1);
    }

    // ---- timeouts ----

    @Test
    void queriesAndOrdersHaveDifferentTimeouts() {
        properties.getResilience().getRetry().setMaxAttempts(1);
        properties.getTimeouts().setQuery(SHORT_TIMEOUT);
        // Well above the 700 ms delay, so the order succeeds even on a busy machine.
        properties.getTimeouts().setOrder(Duration.ofSeconds(5));
        ALPACA.stubFor(
                get("/v2/account").willReturn(okJson(sample("account.json")).withFixedDelay(700)));
        ALPACA.stubFor(post("/v2/orders")
                .willReturn(okJson(sample("order-limit-eth-usd.json")).withFixedDelay(700)));
        ALPACA.stubFor(delete("/v2/orders/" + ORDER_ID)
                .willReturn(aResponse().withStatus(204).withFixedDelay(700)));
        AlpacaTradingApi api = trading();

        assertThatThrownBy(api::getAccount)
                .isInstanceOf(AlpacaUnavailableException.class)
                .hasMessageContaining("trading.getAccount");
        assertThat(api.placeOrder(order(CLIENT_ORDER_ID)).id()).isEqualTo(ORDER_ID);
        api.cancelOrder(ORDER_ID);
    }

    @Test
    void marketDataUsesTheQueryTimeout() {
        properties.getResilience().getRetry().setMaxAttempts(1);
        properties.getTimeouts().setQuery(Duration.ofMillis(300));
        properties.getTimeouts().setOrder(Duration.ofSeconds(5));
        ALPACA.stubFor(get(urlPathEqualTo(QUOTES))
                .willReturn(okJson(sample("quotes.json")).withFixedDelay(700)));

        assertThatThrownBy(() -> marketData().getLatestQuotes("BTC/USD"))
                .isInstanceOf(AlpacaUnavailableException.class);
    }

    // ---- circuit breaker ----

    @Test
    void circuitOpensFailsFastAndRecovers() {
        smallCircuit();
        ALPACA.stubFor(get("/v2/account").willReturn(aResponse().withStatus(503)));
        AlpacaTradingApi api = trading();
        for (int i = 0; i < 4; i++) {
            assertThatThrownBy(api::getAccount).isInstanceOf(AlpacaUnavailableException.class);
        }
        assertThat(circuitState(AlpacaClientFactory.TRADING, "open")).isEqualTo(1.0);

        assertThatThrownBy(api::getAccount)
                .isInstanceOf(AlpacaCircuitOpenException.class)
                .hasMessage("Alpaca circuit breaker alpaca-trading is open; getAccount was not sent");
        assertRequests(getRequestedFor(urlEqualTo("/v2/account")), 4);

        ALPACA.stubFor(get("/v2/account").willReturn(okJson(sample("account.json"))));
        await().atMost(Duration.ofSeconds(30))
                .pollInterval(Duration.ofMillis(100))
                .ignoreExceptionsInstanceOf(AlpacaCircuitOpenException.class)
                .untilAsserted(() -> assertThat(api.getAccount().status()).isEqualTo("ACTIVE"));
        api.getAccount();
        assertThat(circuitState(AlpacaClientFactory.TRADING, "closed")).isEqualTo(1.0);
    }

    @Test
    void rejectionsDoNotOpenTheCircuit() {
        smallCircuit();
        ALPACA.stubFor(get("/v2/orders/" + ORDER_ID).willReturn(aResponse().withStatus(404)));
        ALPACA.stubFor(get("/v2/positions").willReturn(aResponse().withStatus(429)));
        AlpacaTradingApi api = trading();

        for (int i = 0; i < 10; i++) {
            assertThatThrownBy(() -> api.getOrder(ORDER_ID)).isInstanceOf(AlpacaNotFoundException.class);
            assertThatThrownBy(api::listPositions).isInstanceOf(AlpacaRateLimitedException.class);
        }

        assertThat(circuitState(AlpacaClientFactory.TRADING, "closed")).isEqualTo(1.0);
    }

    @Test
    void marketDataFailuresDoNotAffectTrading() {
        smallCircuit();
        ALPACA.stubFor(get(urlPathEqualTo(QUOTES)).willReturn(aResponse().withStatus(503)));
        ALPACA.stubFor(get("/v2/account").willReturn(okJson(sample("account.json"))));
        AlpacaMarketDataApi data = marketData();
        AlpacaTradingApi api = trading();

        for (int i = 0; i < 5; i++) {
            assertThatThrownBy(() -> data.getLatestQuotes("BTC/USD")).isInstanceOf(AlpacaUnavailableException.class);
        }

        assertThat(circuitState(AlpacaClientFactory.MARKET_DATA, "open")).isEqualTo(1.0);
        assertThat(api.getAccount().status()).isEqualTo("ACTIVE");
        assertThat(circuitState(AlpacaClientFactory.TRADING, "closed")).isEqualTo(1.0);
    }

    // ---- bulkhead ----

    @Test
    void slowMarketDataCannotBlockTrading() {
        properties.getResilience().getRetry().setMaxAttempts(1);
        properties.getTimeouts().setQuery(Duration.ofSeconds(5));
        properties.getResilience().getBulkhead().setMarketDataMaxConcurrentCalls(1);
        properties.getResilience().getBulkhead().setMaxWait(Duration.ZERO);
        ALPACA.stubFor(get(urlPathEqualTo(QUOTES))
                .willReturn(okJson(sample("quotes.json")).withFixedDelay(1_500)));
        ALPACA.stubFor(get("/v2/account").willReturn(okJson(sample("account.json"))));
        AlpacaMarketDataApi data = marketData();
        AlpacaTradingApi api = trading();

        CompletableFuture<?> slow = CompletableFuture.runAsync(() -> data.getLatestQuotes("BTC/USD"));
        await().atMost(Duration.ofSeconds(30))
                .until(() ->
                        ALPACA.findAll(getRequestedFor(urlPathEqualTo(QUOTES))).size() == 1);

        assertThatThrownBy(() -> data.getLatestQuotes("ETH/USD"))
                .isInstanceOf(AlpacaUnavailableException.class)
                .hasMessageContaining("bulkhead alpaca-market-data");
        assertThat(api.getAccount().status()).isEqualTo("ACTIVE");
        slow.join();
    }

    private void smallCircuit() {
        properties.getResilience().getRetry().setMaxAttempts(1);
        properties.getResilience().getCircuitBreaker().setMinimumNumberOfCalls(4);
        properties.getResilience().getCircuitBreaker().setSlidingWindowSize(4);
        properties.getResilience().getCircuitBreaker().setWaitInOpenState(Duration.ofMillis(500));
        properties.getResilience().getCircuitBreaker().setPermittedCallsInHalfOpenState(2);
    }

    private static PlaceOrderRequest order(String clientOrderId) {
        return new PlaceOrderRequest(
                Symbol.parse("ETH/USD").value(),
                OrderSide.BUY,
                OrderType.LIMIT,
                TimeInForce.GTC,
                new BigDecimal("0.02"),
                null,
                new BigDecimal("2100"),
                clientOrderId);
    }

    /** The stub answers with the given responses in turn; the last one repeats. */
    private static void sequence(Supplier<MappingBuilder> request, ResponseDefinitionBuilder... responses) {
        String state = STARTED;
        for (int i = 0; i < responses.length; i++) {
            String next = i == responses.length - 1 ? state : "step-" + (i + 1);
            ALPACA.stubFor(request.get()
                    .inScenario("sequence")
                    .whenScenarioStateIs(state)
                    .willReturn(responses[i])
                    .willSetStateTo(next));
            state = next;
        }
    }

    private static void assertRequests(RequestPatternBuilder pattern, int count) {
        assertThat(ALPACA.findAll(pattern)).hasSize(count);
    }

    private double circuitState(String name, String state) {
        Gauge gauge = meters.find("resilience4j.circuitbreaker.state")
                .tag("name", name)
                .tag("state", state)
                .gauge();
        return gauge == null ? -1 : gauge.value();
    }
}
