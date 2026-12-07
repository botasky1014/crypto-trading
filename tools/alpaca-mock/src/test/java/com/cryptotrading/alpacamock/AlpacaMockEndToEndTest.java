package com.cryptotrading.alpacamock;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import com.cryptotrading.alpaca.error.AlpacaNotFoundException;
import com.cryptotrading.alpaca.error.AlpacaRateLimitedException;
import com.cryptotrading.alpaca.error.AlpacaRejectedException;
import com.cryptotrading.alpaca.model.Symbol;
import com.cryptotrading.alpaca.model.marketdata.Orderbook;
import com.cryptotrading.alpaca.model.stream.OrderbookUpdate;
import com.cryptotrading.alpaca.model.stream.QuoteTick;
import com.cryptotrading.alpaca.model.stream.TradeUpdate;
import com.cryptotrading.alpaca.model.stream.TradeUpdateEvent;
import com.cryptotrading.alpaca.model.trading.Account;
import com.cryptotrading.alpaca.model.trading.Activity;
import com.cryptotrading.alpaca.model.trading.Order;
import com.cryptotrading.alpaca.model.trading.OrderSide;
import com.cryptotrading.alpaca.model.trading.OrderStatus;
import com.cryptotrading.alpaca.model.trading.PlaceOrderRequest;
import com.cryptotrading.alpaca.model.trading.Position;
import com.cryptotrading.alpaca.model.trading.TimeInForce;
import com.cryptotrading.alpaca.stream.MarketDataListener;
import com.cryptotrading.alpaca.stream.MarketDataStream;
import com.cryptotrading.alpaca.stream.StreamState;
import com.cryptotrading.alpaca.stream.TradeUpdatesStream;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.TestPropertySource;

/**
 * The mock driven through the Alpaca starter's own REST client and streams, as the services will use it:
 * orders with partial and full fills, cancels, the market data stream, every fault and the reset.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestPropertySource(locations = "classpath:mock-test.properties")
class AlpacaMockEndToEndTest {

    private static final Symbol BTC = Symbol.parse("BTC/USD");

    @LocalServerPort
    private int port;

    private MockClients clients;
    private TradeUpdatesStream tradeStream;
    private final List<TradeUpdate> updates = new CopyOnWriteArrayList<>();
    private MarketDataStream marketStream;

    @BeforeEach
    void connect() {
        clients = new MockClients(port);
        clients.reset();
        tradeStream = clients.tradeUpdatesStream();
        tradeStream.addListener(updates::add);
        tradeStream.start();
        await().atMost(Duration.ofSeconds(5)).until(() -> tradeStream.state() == StreamState.CONNECTED);
    }

    @AfterEach
    void disconnect() {
        tradeStream.stop();
        if (marketStream != null) {
            marketStream.stop();
        }
        clients.reset();
    }

    @Test
    void servesAccountAssetsAndPositionsInAlpacasFormat() {
        Account account = clients.trading.getAccount();
        assertThat(account.cash()).isEqualByComparingTo("100000");
        assertThat(account.status()).isEqualTo("ACTIVE");
        assertThat(clients.trading.listCryptoAssets()).hasSize(5);
        // BTC%2FUSD in the path: Tomcat must pass the encoded slash through.
        assertThat(clients.trading.getAsset(BTC).minOrderSize()).isEqualByComparingTo("0.000022899");
        assertThat(clients.trading.listPositions()).extracting(Position::symbol).containsExactly("BTCUSD", "ETHUSD");
        assertThatThrownBy(() -> clients.trading.getAsset("XYZUSD")).isInstanceOf(AlpacaNotFoundException.class);
    }

    @Test
    void limitOrderIsNewThenFilledWhenThePriceCrosses() {
        clients.book("BTC/USD", "[{\"p\":97000,\"s\":1}]", "[{\"p\":97010,\"s\":1}]");
        Order accepted = clients.trading.placeOrder(PlaceOrderRequest.limit(
                BTC, OrderSide.BUY, new BigDecimal("0.1"), new BigDecimal("96990"), TimeInForce.GTC, "e2e-fill"));
        assertThat(accepted.status()).isEqualTo(OrderStatus.PENDING_NEW);
        awaitEvents(TradeUpdateEvent.PENDING_NEW, TradeUpdateEvent.NEW);

        clients.book("BTC/USD", "[{\"p\":96900,\"s\":1}]", "[{\"p\":96950,\"s\":1}]");

        awaitEvents(TradeUpdateEvent.PENDING_NEW, TradeUpdateEvent.NEW, TradeUpdateEvent.FILL);
        TradeUpdate fill = updates.getLast();
        assertThat(fill.price()).isEqualByComparingTo("96990");
        assertThat(fill.qty()).isEqualByComparingTo("0.1");
        assertThat(fill.positionQty()).isEqualByComparingTo("0.59985");
        assertThat(fill.order()).isNotNull();
        assertThat(fill.order().status()).isEqualTo(OrderStatus.FILLED);
        Order order = clients.trading.getOrderByClientOrderId("e2e-fill");
        assertThat(order.status()).isEqualTo(OrderStatus.FILLED);
        assertThat(order.filledAvgPrice()).isEqualByComparingTo("96990");
        assertThat(clients.trading.getAccount().cash()).isEqualByComparingTo("90301");
        assertThat(clients.trading.listActivities(Activity.CRYPTO_FEE, null, null, null))
                .singleElement()
                .satisfies(fee -> assertThat(fee.qty()).isEqualByComparingTo("-0.00015"));
        assertThat(clients.trading.listActivities(Activity.FILL, null, null, null))
                .hasSize(1);
    }

    @Test
    void partialFillThenCancel() {
        clients.book("BTC/USD", "[{\"p\":96900,\"s\":1}]", "[{\"p\":97000,\"s\":0.05}]");
        Order accepted = clients.trading.placeOrder(PlaceOrderRequest.limit(
                BTC, OrderSide.BUY, new BigDecimal("0.2"), new BigDecimal("97000"), TimeInForce.GTC, "e2e-partial"));
        awaitEvents(TradeUpdateEvent.PENDING_NEW, TradeUpdateEvent.NEW, TradeUpdateEvent.PARTIAL_FILL);
        assertThat(clients.trading.listOpenOrders())
                .singleElement()
                .satisfies(o -> assertThat(o.status()).isEqualTo(OrderStatus.PARTIALLY_FILLED));

        clients.trading.cancelOrder(accepted.id());

        awaitEvents(
                TradeUpdateEvent.PENDING_NEW,
                TradeUpdateEvent.NEW,
                TradeUpdateEvent.PARTIAL_FILL,
                TradeUpdateEvent.CANCELED);
        Order canceled = clients.trading.getOrder(accepted.id());
        assertThat(canceled.status()).isEqualTo(OrderStatus.CANCELED);
        assertThat(canceled.filledQty()).isEqualByComparingTo("0.05");
        assertThat(clients.trading.listOpenOrders()).isEmpty();
        assertThatThrownBy(() -> clients.trading.cancelOrder(accepted.id()))
                .isInstanceOf(AlpacaRejectedException.class);
    }

    @Test
    void marketDataStreamGetsTheBookAsSnapshotAndQuotes() {
        clients.book("BTC/USD", "[{\"p\":97000,\"s\":1}]", "[{\"p\":97010.5,\"s\":0.25}]");
        List<OrderbookUpdate> books = new CopyOnWriteArrayList<>();
        List<QuoteTick> quotes = new CopyOnWriteArrayList<>();
        marketStream = clients.marketDataStream();
        marketStream.addListener(new MarketDataListener() {
            @Override
            public void onOrderbook(OrderbookUpdate orderbook) {
                books.add(orderbook);
            }

            @Override
            public void onQuote(QuoteTick quote) {
                quotes.add(quote);
            }
        });
        marketStream.setSymbols(Set.of(BTC));
        marketStream.start();

        // Subscribing sends the current book first.
        await().atMost(Duration.ofSeconds(5)).until(() -> books.size() == 1);
        assertThat(books.getFirst().reset()).isTrue();
        assertThat(books.getFirst().asks().getFirst().price()).isEqualByComparingTo("97010.5");
        assertThat(marketStream.confirmedSubscriptions().get("orderbooks")).containsExactly("BTC/USD");

        clients.book("BTC/USD", "[{\"p\":97001,\"s\":2}]", "[{\"p\":97002,\"s\":3}]");

        await().atMost(Duration.ofSeconds(5)).until(() -> books.size() == 2 && quotes.size() == 1);
        assertThat(quotes.getFirst().bidPrice()).isEqualByComparingTo("97001");
        assertThat(quotes.getFirst().askSize()).isEqualByComparingTo("3");
        Orderbook rest = clients.marketData
                .getLatestOrderbooks(List.of(BTC))
                .orderbooks()
                .get("BTC/USD");
        assertThat(rest.bids().getFirst().price()).isEqualByComparingTo("97001");
        assertThat(clients.marketData.getLatestQuotes(List.of(BTC)).quotes()).containsKey("BTC/USD");
    }

    @Test
    void rate429FaultRejectsEveryRequestUntilCleared() {
        clients.post("/admin/faults", "{\"rate429\":1.0}");
        assertThatThrownBy(clients.trading::getAccount).isInstanceOf(AlpacaRateLimitedException.class);
        assertThatThrownBy(clients.trading::listPositions).isInstanceOf(AlpacaRateLimitedException.class);

        clients.admin.delete().uri("/admin/faults").retrieve().toBodilessEntity();

        assertThat(clients.trading.getAccount().cash()).isEqualByComparingTo("100000");
    }

    @Test
    void rejectFaultRefusesNewOrdersWithoutCreatingThem() {
        clients.post("/admin/faults", "{\"reject_rate\":1.0}");

        assertThatThrownBy(() -> clients.trading.placeOrder(PlaceOrderRequest.limit(
                        BTC,
                        OrderSide.BUY,
                        new BigDecimal("0.1"),
                        new BigDecimal("96990"),
                        TimeInForce.GTC,
                        "e2e-rej")))
                .isInstanceOfSatisfying(
                        AlpacaRejectedException.class,
                        e -> assertThat(e.httpStatus()).isEqualTo(403));
        assertThatThrownBy(() -> clients.trading.getOrderByClientOrderId("e2e-rej"))
                .isInstanceOf(AlpacaNotFoundException.class);
        // Other calls are not affected.
        assertThat(clients.trading.getAccount().cash()).isEqualByComparingTo("100000");
    }

    @Test
    void delayFaultSlowsDownEveryRequest() {
        clients.post("/admin/faults", "{\"delay_ms\":400}");
        long start = System.nanoTime();
        clients.trading.getAccount();
        assertThat(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)).isGreaterThanOrEqualTo(400);
    }

    @Test
    void disconnectFaultClosesBothStreamsAndTheyReconnect() {
        marketStream = clients.marketDataStream();
        marketStream.setSymbols(Set.of(BTC));
        marketStream.start();
        await().atMost(Duration.ofSeconds(5)).until(() -> marketStream.state() == StreamState.CONNECTED);

        String result = clients.admin
                .post()
                .uri("/admin/faults/disconnect")
                .body("{\"stream\":\"all\"}")
                .retrieve()
                .body(String.class);

        assertThat(result).isEqualTo("{\"closed\":2}");
        await().atMost(Duration.ofSeconds(5))
                .until(() -> clients.reconnects(MarketDataStream.NAME) >= 1
                        && clients.reconnects(TradeUpdatesStream.NAME) >= 1
                        && marketStream.state() == StreamState.CONNECTED
                        && tradeStream.state() == StreamState.CONNECTED);
        // Only one stream this time.
        clients.post("/admin/faults/disconnect", "{\"stream\":\"trade-updates\"}");
        await().atMost(Duration.ofSeconds(5)).until(() -> clients.reconnects(TradeUpdatesStream.NAME) >= 2);
        assertThat(clients.reconnects(MarketDataStream.NAME)).isEqualTo(1);
    }

    @Test
    void dropFaultLosesTradeUpdates() throws InterruptedException {
        clients.post("/admin/faults", "{\"drop_rate\":1.0}");
        placeRestingOrder("drop-1");
        TimeUnit.MILLISECONDS.sleep(500);
        assertThat(updates).isEmpty();
        assertThat(clients.trading.getOrderByClientOrderId("drop-1").status()).isEqualTo(OrderStatus.NEW);
    }

    @Test
    void duplicateFaultSendsTradeUpdatesTwice() {
        clients.post("/admin/faults", "{\"duplicate_rate\":1.0}");
        placeRestingOrder("dup-1");
        awaitEvents(
                TradeUpdateEvent.PENDING_NEW, TradeUpdateEvent.PENDING_NEW, TradeUpdateEvent.NEW, TradeUpdateEvent.NEW);
        assertThat(updates.get(0).raw()).isEqualTo(updates.get(1).raw());
        assertThat(updates.get(2).raw()).isEqualTo(updates.get(3).raw());
    }

    @Test
    void reorderFaultSendsATradeUpdateAfterTheNextOne() {
        clients.post("/admin/faults", "{\"reorder_rate\":1.0}");
        placeRestingOrder("swapped");
        // pending_new is held back and follows new.
        awaitEvents(TradeUpdateEvent.NEW, TradeUpdateEvent.PENDING_NEW);
    }

    @Test
    void reorderFaultReleasesAHeldUpdateAfterTheMaximumHold() {
        Order order = placeRestingOrder("alone");
        awaitEvents(TradeUpdateEvent.PENDING_NEW, TradeUpdateEvent.NEW);
        clients.post("/admin/faults", "{\"reorder_rate\":1.0}");

        // The cancel is the only event: nothing follows it, so it waits for reorder-max-hold (3s in the tests).
        long start = System.nanoTime();
        clients.trading.cancelOrder(order.id());
        awaitEvents(TradeUpdateEvent.PENDING_NEW, TradeUpdateEvent.NEW, TradeUpdateEvent.CANCELED);
        assertThat(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)).isGreaterThanOrEqualTo(2500);
    }

    @Test
    void resetRestoresTheInitialAccount() {
        clients.book("BTC/USD", "[{\"p\":96900,\"s\":1}]", "[{\"p\":97000,\"s\":1}]");
        Order order = clients.trading.placeOrder(
                PlaceOrderRequest.marketQty(BTC, OrderSide.BUY, new BigDecimal("0.1"), TimeInForce.GTC, "reset-1"));
        clients.post("/admin/faults", "{\"delay_ms\":10}");
        assertThat(clients.trading.getAccount().cash()).isEqualByComparingTo("90300");

        clients.reset();

        assertThat(clients.trading.getAccount().cash()).isEqualByComparingTo("100000");
        assertThat(clients.trading.listPositions())
                .extracting(Position::qty)
                .containsExactly(new BigDecimal("0.5"), new BigDecimal("5"));
        assertThatThrownBy(() -> clients.trading.getOrder(order.id())).isInstanceOf(AlpacaNotFoundException.class);
        assertThat(clients.admin.get().uri("/admin/faults").retrieve().body(String.class))
                .contains("\"delay_ms\":0");
        // The trade updates connection survives a reset.
        assertThat(tradeStream.state()).isEqualTo(StreamState.CONNECTED);
    }

    @Test
    void restCallsNeedTheApiKey() throws Exception {
        HttpResponse<String> response = HttpClient.newHttpClient()
                .send(
                        HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/v2/account"))
                                .build(),
                        HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).isEqualTo(401);
        assertThat(response.body()).isEqualTo("{\"code\":40110000,\"message\":\"request is not authorized\"}");
    }

    @Test
    void aSecondMarketDataConnectionWithTheSameKeyIsRefused() throws Exception {
        marketStream = clients.marketDataStream();
        marketStream.start();
        await().atMost(Duration.ofSeconds(5)).until(() -> marketStream.state() == StreamState.CONNECTED);

        List<String> received = new CopyOnWriteArrayList<>();
        WebSocket second = HttpClient.newHttpClient()
                .newWebSocketBuilder()
                .buildAsync(URI.create("ws://localhost:" + port + "/v1beta3/crypto/us"), new WebSocket.Listener() {
                    @Override
                    public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
                        received.add(data.toString());
                        webSocket.request(1);
                        return null;
                    }
                })
                .get(5, TimeUnit.SECONDS);
        var _ = second.sendText(
                "{\"action\":\"auth\",\"key\":\"" + MockClients.KEY_ID + "\",\"secret\":\"" + MockClients.SECRET_KEY
                        + "\"}",
                true);

        await().atMost(Duration.ofSeconds(5)).until(() -> received.size() == 2);
        assertThat(received.get(0)).isEqualTo("[{\"T\":\"success\",\"msg\":\"connected\"}]");
        assertThat(received.get(1)).isEqualTo("[{\"T\":\"error\",\"code\":406,\"msg\":\"connection limit exceeded\"}]");
        assertThat(marketStream.state()).isEqualTo(StreamState.CONNECTED);
    }

    private Order placeRestingOrder(String clientOrderId) {
        return clients.trading.placeOrder(PlaceOrderRequest.limit(
                BTC, OrderSide.BUY, new BigDecimal("0.001"), new BigDecimal("50000"), TimeInForce.GTC, clientOrderId));
    }

    private void awaitEvents(TradeUpdateEvent... expected) {
        await().atMost(Duration.ofSeconds(5)).until(() -> updates.size() >= expected.length);
        assertThat(updates).extracting(TradeUpdate::event).containsExactly(expected);
    }
}
