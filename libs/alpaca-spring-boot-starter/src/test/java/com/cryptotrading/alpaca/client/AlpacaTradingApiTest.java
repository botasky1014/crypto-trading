package com.cryptotrading.alpaca.client;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.delete;
import static com.github.tomakehurst.wiremock.client.WireMock.deleteRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.notContaining;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import com.cryptotrading.alpaca.config.AlpacaLiveEndpointException;
import com.cryptotrading.alpaca.error.AlpacaException;
import com.cryptotrading.alpaca.error.AlpacaNotFoundException;
import com.cryptotrading.alpaca.error.AlpacaRateLimitedException;
import com.cryptotrading.alpaca.error.AlpacaRejectedException;
import com.cryptotrading.alpaca.error.AlpacaUnavailableException;
import com.cryptotrading.alpaca.model.Symbol;
import com.cryptotrading.alpaca.model.trading.Account;
import com.cryptotrading.alpaca.model.trading.Activity;
import com.cryptotrading.alpaca.model.trading.Asset;
import com.cryptotrading.alpaca.model.trading.Order;
import com.cryptotrading.alpaca.model.trading.OrderSide;
import com.cryptotrading.alpaca.model.trading.OrderStatus;
import com.cryptotrading.alpaca.model.trading.OrderType;
import com.cryptotrading.alpaca.model.trading.PlaceOrderRequest;
import com.cryptotrading.alpaca.model.trading.Position;
import com.cryptotrading.alpaca.model.trading.TimeInForce;
import com.github.tomakehurst.wiremock.http.Fault;
import java.math.BigDecimal;
import java.net.URI;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.slf4j.LoggerFactory;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

class AlpacaTradingApiTest extends AlpacaApiTestSupport {

    private static final UUID ORDER_ID = UUID.fromString("61e69015-8549-4bfd-b9c3-01e75843f47d");
    private static final String CLIENT_ORDER_ID = "ct-0b1f6a2e-3c4d-4e5f-8a9b-0c1d2e3f4a5b";

    private AlpacaTradingApi api;

    @BeforeEach
    void createClient() {
        api = AlpacaClientFactory.trading(properties, observations);
    }

    // ---- account ----

    @Test
    void getAccountSendsTheKeyHeadersAndReadsDecimalStrings() {
        ALPACA.stubFor(get("/v2/account").willReturn(okJson(sample("account.json"))));

        Account account = api.getAccount();

        assertThat(account.status()).isEqualTo("ACTIVE");
        assertThat(account.cryptoStatus()).isEqualTo("ACTIVE");
        assertThat(account.cash()).isEqualByComparingTo("100000");
        assertThat(account.nonMarginableBuyingPower()).isEqualByComparingTo("100000");
        assertThat(account.tradingBlocked()).isFalse();
        assertThat(account.createdAt()).isEqualTo(Instant.parse("2026-11-20T08:15:30.123456Z"));
        ALPACA.verify(getRequestedFor(urlEqualTo("/v2/account"))
                .withHeader("APCA-API-KEY-ID", equalTo(KEY_ID))
                .withHeader("APCA-API-SECRET-KEY", equalTo(SECRET_KEY)));
        assertThat(recorded("GET /v2/account", "200")).isEqualTo(1);
    }

    @Test
    void serverErrorIsUnavailable() {
        ALPACA.stubFor(get("/v2/account").willReturn(aResponse().withStatus(503).withBody("upstream down")));

        assertThatThrownBy(() -> api.getAccount())
                .isInstanceOf(AlpacaUnavailableException.class)
                .hasMessage("Alpaca failed GET /v2/account: HTTP 503, upstream down");
        assertThat(recorded("GET /v2/account", "503")).isEqualTo(1);
    }

    // ---- assets ----

    @Test
    void listCryptoAssetsReadsPrecision() {
        ALPACA.stubFor(get(urlPathEqualTo("/v2/assets"))
                .withQueryParam("asset_class", equalTo("crypto"))
                .withQueryParam("status", equalTo("active"))
                .willReturn(okJson(sample("assets-crypto.json"))));

        List<Asset> assets = api.listCryptoAssets();

        assertThat(assets).extracting(Asset::symbol).containsExactly("BTC/USD", "ETH/USD");
        Asset btc = assets.getFirst();
        assertThat(btc.assetClass()).isEqualTo("crypto");
        assertThat(btc.minOrderSize()).isEqualByComparingTo("0.0001");
        assertThat(btc.minTradeIncrement()).isEqualByComparingTo("0.0001");
        assertThat(btc.priceIncrement()).isEqualByComparingTo("1");
        assertThat(assets.get(1).minTradeIncrement()).isEqualTo(new BigDecimal("0.000000001"));
    }

    @Test
    void rateLimitedIsMappedTo429Exception() {
        ALPACA.stubFor(get(urlPathEqualTo("/v2/assets"))
                .willReturn(aResponse().withStatus(429).withBody(sample("error-429.json"))));

        assertThatThrownBy(() -> api.listCryptoAssets())
                .isInstanceOf(AlpacaRateLimitedException.class)
                .hasMessageContaining("HTTP 429")
                .hasMessageContaining("rate limit exceeded");
        assertThat(recorded("GET /v2/assets", "429")).isEqualTo(1);
    }

    @Test
    void rateLimitedFreezesTheGlobalBucket() {
        CountingRateLimiter limiter = new CountingRateLimiter(false);
        AlpacaTradingApi limited = AlpacaClientFactory.trading(properties, observations, limiter);
        ALPACA.stubFor(
                get("/v2/positions").willReturn(aResponse().withStatus(429).withBody(sample("error-429.json"))));
        ALPACA.stubFor(get("/v2/account").willReturn(aResponse().withStatus(500)));

        assertThatThrownBy(limited::listPositions).isInstanceOf(AlpacaRateLimitedException.class);
        assertThatThrownBy(limited::getAccount).isInstanceOf(AlpacaUnavailableException.class);

        assertThat(limiter.rateLimited).hasValue(1);
    }

    @Test
    void failingRateLimiterDoesNotHideThe429() {
        CountingRateLimiter limiter = new CountingRateLimiter(true);
        AlpacaTradingApi limited = AlpacaClientFactory.trading(properties, observations, limiter);
        ALPACA.stubFor(get("/v2/positions").willReturn(aResponse().withStatus(429)));

        assertThatThrownBy(limited::listPositions).isInstanceOf(AlpacaRateLimitedException.class);
        assertThat(limiter.rateLimited).hasValue(1);
    }

    @Test
    void getAssetEncodesTheSlashOfThePair() {
        ALPACA.stubFor(get(urlEqualTo("/v2/assets/BTC%2FUSD")).willReturn(okJson(sample("asset-btc-usd.json"))));

        Asset asset = api.getAsset(Symbol.parse("BTC/USD"));

        assertThat(asset.symbol()).isEqualTo("BTC/USD");
        assertThat(asset.tradable()).isTrue();
        assertThat(recorded("GET /v2/assets/{symbolOrAssetId}", "200")).isEqualTo(1);
    }

    @Test
    void unknownAssetIsNotFound() {
        ALPACA.stubFor(get(urlEqualTo("/v2/assets/XYZ%2FUSD"))
                .willReturn(aResponse().withStatus(404).withBody(sample("error-404.json"))));

        AlpacaNotFoundException e =
                catchThrowableOfType(AlpacaNotFoundException.class, () -> api.getAsset(Symbol.parse("XYZ/USD")));

        assertThat(e.httpStatus()).isEqualTo(404);
        assertThat(e.alpacaCode()).isEqualTo(40410000L);
        assertThat(e).hasMessage("Alpaca rejected GET /v2/assets/XYZ%2FUSD: HTTP 404, code 40410000, order not found");
    }

    // ---- orders ----

    @Test
    void placeLimitOrderSendsPlainDecimalStringsAndNoNulls() {
        ALPACA.stubFor(post("/v2/orders").willReturn(okJson(sample("order-limit-eth-usd.json"))));

        Order order = api.placeOrder(PlaceOrderRequest.limit(
                Symbol.parse("ETH/USD"),
                OrderSide.BUY,
                new BigDecimal("0.020"),
                new BigDecimal("2.1E+3"),
                TimeInForce.GTC,
                CLIENT_ORDER_ID));

        ALPACA.verify(postRequestedFor(urlEqualTo("/v2/orders"))
                .withHeader("Content-Type", equalTo("application/json"))
                .withRequestBody(equalToJson("""
                        {"symbol": "ETH/USD", "side": "buy", "type": "limit", "time_in_force": "gtc",
                         "qty": "0.020", "limit_price": "2100", "client_order_id": "%s"}
                        """.formatted(CLIENT_ORDER_ID)))
                .withRequestBody(notContaining("notional")));
        assertThat(order.id()).isEqualTo(ORDER_ID);
        assertThat(order.clientOrderId()).isEqualTo(CLIENT_ORDER_ID);
        assertThat(order.status()).isEqualTo(OrderStatus.PENDING_NEW);
        assertThat(order.type()).isEqualTo(OrderType.LIMIT);
        assertThat(order.timeInForce()).isEqualTo(TimeInForce.GTC);
        assertThat(order.qty()).isEqualByComparingTo("0.02");
        assertThat(order.filledQty()).isEqualByComparingTo("0");
        assertThat(order.limitPrice()).isEqualByComparingTo("2100");
        assertThat(order.filledAvgPrice()).isNull();
        assertThat(order.notional()).isNull();
        assertThat(recorded("POST /v2/orders", "200")).isEqualTo(1);
    }

    @Test
    void placeMarketOrderByNotional() {
        ALPACA.stubFor(post("/v2/orders").willReturn(okJson(sample("order-limit-eth-usd.json"))));

        api.placeOrder(PlaceOrderRequest.marketNotional(
                Symbol.parse("BTC/USD"), OrderSide.BUY, new BigDecimal("50"), TimeInForce.IOC, CLIENT_ORDER_ID));

        ALPACA.verify(postRequestedFor(urlEqualTo("/v2/orders"))
                .withRequestBody(equalToJson("""
                        {"symbol": "BTC/USD", "side": "buy", "type": "market", "time_in_force": "ioc",
                         "notional": "50", "client_order_id": "%s"}
                        """.formatted(CLIENT_ORDER_ID))));
    }

    @Test
    void invalidOrderIsRejectedWithAlpacaCode() {
        ALPACA.stubFor(post("/v2/orders")
                .willReturn(aResponse().withStatus(422).withBody(sample("error-422-limit-price.json"))));

        AlpacaRejectedException e = catchThrowableOfType(
                AlpacaRejectedException.class,
                () -> api.placeOrder(PlaceOrderRequest.limit(
                        Symbol.parse("ETH/USD"),
                        OrderSide.BUY,
                        BigDecimal.ONE,
                        new BigDecimal("290.123"),
                        TimeInForce.GTC,
                        CLIENT_ORDER_ID)));

        assertThat(e).isNotInstanceOf(AlpacaNotFoundException.class);
        assertThat(e.httpStatus()).isEqualTo(422);
        assertThat(e.alpacaCode()).isEqualTo(42210000L);
        assertThat(e.alpacaMessage()).startsWith("invalid limit_price 290.123");
        assertThat(e.getMessage()).doesNotContain(SECRET_KEY).doesNotContain(KEY_ID);
        assertThat(recorded("POST /v2/orders", "422")).isEqualTo(1);
    }

    @Test
    void insufficientBuyingPowerIsRejected() {
        ALPACA.stubFor(post("/v2/orders")
                .willReturn(aResponse().withStatus(403).withBody(sample("error-403-buying-power.json"))));

        AlpacaRejectedException e = catchThrowableOfType(
                AlpacaRejectedException.class,
                () -> api.placeOrder(PlaceOrderRequest.marketQty(
                        Symbol.parse("BTC/USD"), OrderSide.BUY, BigDecimal.ONE, TimeInForce.GTC, CLIENT_ORDER_ID)));

        assertThat(e.httpStatus()).isEqualTo(403);
        assertThat(e.alpacaCode()).isEqualTo(40310000L);
    }

    @Test
    void getOrderById() {
        ALPACA.stubFor(get("/v2/orders/" + ORDER_ID).willReturn(okJson(sample("order-limit-eth-usd.json"))));

        assertThat(api.getOrder(ORDER_ID).symbol()).isEqualTo("ETH/USD");
        assertThat(recorded("GET /v2/orders/{orderId}", "200")).isEqualTo(1);
    }

    @Test
    void unknownOrderIdIsNotFound() {
        UUID unknown = UUID.randomUUID();
        ALPACA.stubFor(get("/v2/orders/" + unknown)
                .willReturn(aResponse().withStatus(404).withBody(sample("error-404.json"))));

        assertThatThrownBy(() -> api.getOrder(unknown)).isInstanceOf(AlpacaNotFoundException.class);
        assertThat(recorded("GET /v2/orders/{orderId}", "404")).isEqualTo(1);
    }

    @Test
    void getOrderByClientOrderId() {
        ALPACA.stubFor(get(urlPathEqualTo("/v2/orders:by_client_order_id"))
                .withQueryParam("client_order_id", equalTo(CLIENT_ORDER_ID))
                .willReturn(okJson(sample("order-limit-eth-usd.json"))));

        assertThat(api.getOrderByClientOrderId(CLIENT_ORDER_ID).id()).isEqualTo(ORDER_ID);
    }

    @Test
    void unknownClientOrderIdIsNotFound() {
        ALPACA.stubFor(get(urlPathEqualTo("/v2/orders:by_client_order_id"))
                .willReturn(aResponse().withStatus(404).withBody(sample("error-404.json"))));

        assertThatThrownBy(() -> api.getOrderByClientOrderId("ct-unknown"))
                .isInstanceOf(AlpacaNotFoundException.class)
                .hasMessageContaining("GET /v2/orders:by_client_order_id");
    }

    @Test
    void cancelOrderAccepts204() {
        ALPACA.stubFor(delete("/v2/orders/" + ORDER_ID).willReturn(aResponse().withStatus(204)));

        api.cancelOrder(ORDER_ID);

        ALPACA.verify(deleteRequestedFor(urlEqualTo("/v2/orders/" + ORDER_ID)));
        assertThat(recorded("DELETE /v2/orders/{orderId}", "204")).isEqualTo(1);
    }

    @Test
    void orderThatIsNoLongerCancelableIsRejected() {
        ALPACA.stubFor(delete("/v2/orders/" + ORDER_ID)
                .willReturn(aResponse()
                        .withStatus(422)
                        .withBody("{\"code\": 42210000, \"message\": \"order is not cancelable\"}")));

        AlpacaRejectedException e =
                catchThrowableOfType(AlpacaRejectedException.class, () -> api.cancelOrder(ORDER_ID));

        assertThat(e.httpStatus()).isEqualTo(422);
        assertThat(e.alpacaMessage()).isEqualTo("order is not cancelable");
    }

    @Test
    void listOpenOrders() {
        ALPACA.stubFor(get(urlPathEqualTo("/v2/orders"))
                .withQueryParam("status", equalTo("open"))
                .withQueryParam("limit", equalTo("500"))
                .withQueryParam("direction", equalTo("desc"))
                .willReturn(okJson(sample("orders-open.json"))));

        assertThat(api.listOpenOrders()).extracting(Order::id).containsExactly(ORDER_ID);
    }

    @Test
    void listOpenOrdersFailsWhenAlpacaFails() {
        ALPACA.stubFor(get(urlPathEqualTo("/v2/orders")).willReturn(aResponse().withStatus(500)));

        assertThatThrownBy(() -> api.listOpenOrders())
                .isInstanceOf(AlpacaUnavailableException.class)
                .hasMessage("Alpaca failed GET /v2/orders: HTTP 500");
    }

    @Test
    void unknownOrderStatusAndFieldsAreTolerated() {
        String order = sample("order-limit-eth-usd.json")
                .replace("\"pending_new\"", "\"some_future_status\"")
                .replace("\"source\": null", "\"source\": null, \"brand_new_field\": {\"x\": 1}");
        ALPACA.stubFor(get("/v2/orders/" + ORDER_ID).willReturn(okJson(order)));

        assertThat(api.getOrder(ORDER_ID).status()).isEqualTo(OrderStatus.UNRECOGNIZED);
    }

    // ---- positions ----

    @Test
    void listPositions() {
        ALPACA.stubFor(get("/v2/positions").willReturn(okJson(sample("positions.json"))));

        List<Position> positions = api.listPositions();

        assertThat(positions).hasSize(1);
        assertThat(positions.getFirst().symbol()).isEqualTo("BTCUSD");
        assertThat(positions.getFirst().qty()).isEqualTo(new BigDecimal("0.0499"));
        assertThat(positions.getFirst().avgEntryPrice()).isEqualTo(new BigDecimal("96500.12"));
    }

    @Test
    void unauthorizedIsRejected() {
        ALPACA.stubFor(get("/v2/positions")
                .willReturn(aResponse()
                        .withStatus(401)
                        .withBody("{\"code\": 40110000, \"message\": \"request is not authorized\"}")));

        AlpacaRejectedException e = catchThrowableOfType(AlpacaRejectedException.class, () -> api.listPositions());

        assertThat(e.httpStatus()).isEqualTo(401);
        assertThat(e.getMessage()).doesNotContain(SECRET_KEY);
    }

    // ---- activities ----

    @Test
    void listCryptoFeeActivities() {
        Instant after = Instant.parse("2026-11-30T00:00:00Z");
        ALPACA.stubFor(get(urlPathEqualTo("/v2/account/activities/CFEE"))
                .withQueryParam("direction", equalTo("desc"))
                .withQueryParam("page_size", equalTo("100"))
                .withQueryParam("after", equalTo("2026-11-30T00:00:00Z"))
                .willReturn(okJson(sample("activities-cfee.json"))));

        List<Activity> fees = api.listActivities(Activity.CRYPTO_FEE, after, null, null);

        assertThat(fees).hasSize(1);
        Activity fee = fees.getFirst();
        assertThat(fee.activityType()).isEqualTo("CFEE");
        assertThat(fee.date()).isEqualTo(LocalDate.of(2022, 8, 12));
        assertThat(fee.symbol()).isEqualTo("ETHUSD");
        assertThat(fee.qty()).isEqualTo(new BigDecimal("-0.000195"));
        assertThat(fee.price()).isEqualTo(new BigDecimal("1884.5"));
        assertThat(fee.transactionTime()).isNull();
        assertThat(recorded("GET /v2/account/activities/{activityType}", "200")).isEqualTo(1);
    }

    @Test
    void invalidActivityQueryIsRejected() {
        ALPACA.stubFor(get(urlPathEqualTo("/v2/account/activities/NOPE"))
                .willReturn(aResponse().withStatus(422).withBody("not json at all")));

        assertThatThrownBy(() -> api.listActivities("NOPE", null, null, "page-1"))
                .isInstanceOf(AlpacaRejectedException.class)
                .hasMessage("Alpaca rejected GET /v2/account/activities/NOPE: HTTP 422, not json at all");
    }

    // ---- transport ----

    @Test
    void readTimeoutIsUnavailable() {
        ALPACA.stubFor(
                get("/v2/account").willReturn(okJson(sample("account.json")).withFixedDelay(2_000)));
        properties.getTimeouts().setQuery(SHORT_TIMEOUT);
        AlpacaTradingApi api = AlpacaClientFactory.trading(properties, observations);

        assertThatThrownBy(() -> api.getAccount())
                .isInstanceOf(AlpacaUnavailableException.class)
                .hasMessageStartingWith("Alpaca not reachable (trading.getAccount)");
        assertThat(recorded("GET /v2/account", "CLIENT_ERROR")).isEqualTo(1);
    }

    @Test
    void brokenConnectionIsUnavailable() {
        ALPACA.stubFor(get("/v2/positions").willReturn(aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER)));

        assertThatThrownBy(() -> api.listPositions()).isInstanceOf(AlpacaUnavailableException.class);
    }

    @Test
    void unreadableResponseIsAnAlpacaException() {
        ALPACA.stubFor(get("/v2/account").willReturn(okJson("{\"id\": ")));

        assertThatThrownBy(() -> api.getAccount())
                .isExactlyInstanceOf(AlpacaException.class)
                .hasMessageStartingWith("Unexpected Alpaca response (trading.getAccount)");
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void credentialsStayOutOfDebugLogs(CapturedOutput output) {
        Logger http = (Logger) LoggerFactory.getLogger("org.springframework.web");
        Logger jdk = (Logger) LoggerFactory.getLogger("jdk.internal.httpclient");
        Level previous = http.getLevel();
        http.setLevel(Level.TRACE);
        jdk.setLevel(Level.TRACE);
        try {
            ALPACA.stubFor(get("/v2/account").willReturn(okJson(sample("account.json"))));
            ALPACA.stubFor(get("/v2/positions").willReturn(aResponse().withStatus(401)));

            api.getAccount();
            assertThatThrownBy(() -> api.listPositions()).isInstanceOf(AlpacaRejectedException.class);
        } finally {
            http.setLevel(previous);
            jdk.setLevel(null);
        }
        assertThat(output).doesNotContain(SECRET_KEY);
    }

    @Test
    void clientCannotBeBuiltForLiveTrading() {
        properties.setTradingUrl(URI.create("https://api.alpaca.markets"));

        assertThatThrownBy(() -> AlpacaClientFactory.trading(properties, observations))
                .isInstanceOf(AlpacaLiveEndpointException.class);
    }
}
