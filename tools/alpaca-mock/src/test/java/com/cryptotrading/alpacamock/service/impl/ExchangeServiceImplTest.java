package com.cryptotrading.alpacamock.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import com.cryptotrading.alpacamock.config.MockJson;
import com.cryptotrading.alpacamock.config.MockProperties;
import com.cryptotrading.alpacamock.model.dto.AccountDto;
import com.cryptotrading.alpacamock.model.dto.ActivityDto;
import com.cryptotrading.alpacamock.model.dto.BarsResponse;
import com.cryptotrading.alpacamock.model.dto.OrderDto;
import com.cryptotrading.alpacamock.model.dto.OrderbookDto;
import com.cryptotrading.alpacamock.model.dto.PlaceOrderBody;
import com.cryptotrading.alpacamock.model.dto.PositionDto;
import com.cryptotrading.alpacamock.model.dto.PriceLevelDto;
import com.cryptotrading.alpacamock.model.dto.SetOrderbookRequest;
import com.cryptotrading.alpacamock.model.dto.TradeUpdateDto;
import com.cryptotrading.alpacamock.model.enums.OrderStatus;
import com.cryptotrading.alpacamock.service.MockApiException;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import tools.jackson.databind.node.ObjectNode;

class ExchangeServiceImplTest {

    private static final String BTC = "BTC/USD";

    private RecordingTradeUpdates updates;
    private ExchangeServiceImpl exchange;

    @BeforeEach
    void setUp() {
        updates = new RecordingTradeUpdates();
        // Coarse trading rules (the real ones are 1e-9 increments), so the increment checks have something to do.
        MockProperties properties = new MockProperties();
        properties.setAssets(List.of(
                new MockProperties.AssetSettings(
                        "BTC/USD", "276e2673-764b-4ab6-a611-caf665ca6340", "0.0001", "0.0001", "1"),
                new MockProperties.AssetSettings(
                        "ETH/USD", "a1733398-6acc-4e92-af24-0d0667f78713", "0.001", "0.000000001", "0.1"),
                new MockProperties.AssetSettings(
                        "SOL/USD", "9226ef75-ba41-4a4b-a1b4-96e1a1b818f0", "0.01", "0.000000001", "0.01")));
        exchange = new ExchangeServiceImpl(properties, updates, Clock.systemUTC());
    }

    // ---- account ----

    @Test
    void startsWithTheConfiguredCashAndPositions() {
        AccountDto account = exchange.account();
        assertThat(account.cash()).isEqualTo("100000");
        assertThat(account.buyingPower()).isEqualTo("100000");
        // 100000 + 0.5 * 95000 + 5 * 3500 (no market data: positions at their entry price)
        assertThat(account.equity()).isEqualTo("165000");
        assertThat(account.status()).isEqualTo("ACTIVE");
        assertThat(exchange.positions())
                .extracting(PositionDto::symbol, PositionDto::qty, PositionDto::avgEntryPrice)
                .containsExactly(tuple("BTCUSD", "0.5", "95000"), tuple("ETHUSD", "5", "3500"));
    }

    // ---- matching ----

    @Test
    void restingLimitBuyFillsAtItsLimitWhenTheBookCrosses() {
        book(BTC, levels("97000", "1"), levels("97010", "1"));
        OrderDto accepted = exchange.placeOrder(limit("buy", "0.2", "96000", "gtc", "c-1"));

        assertThat(accepted.status()).isEqualTo(OrderStatus.PENDING_NEW);
        assertThat(accepted.filledQty()).isEqualTo("0");
        assertThat(exchange.order(accepted.id()).status()).isEqualTo(OrderStatus.NEW);
        assertThat(updates.eventNames()).containsExactly("pending_new", "new");
        assertThat(exchange.account().buyingPower()).isEqualTo("80800");

        // The market drops through the limit: the resting order is the maker and trades at 96000.
        book(BTC, levels("95800", "1"), levels("95900", "0.05", "95950", "1"));

        assertThat(updates.eventNames()).containsExactly("pending_new", "new", "partial_fill", "fill");
        TradeUpdateDto partial = updates.events.get(2);
        assertThat(partial.price()).isEqualTo("96000");
        assertThat(partial.qty()).isEqualTo("0.05");
        assertThat(partial.order().status()).isEqualTo(OrderStatus.PARTIALLY_FILLED);
        TradeUpdateDto fill = updates.events.get(3);
        assertThat(fill.qty()).isEqualTo("0.15");
        // 0.5 + 0.2 bought - 0.0003 fee (maker 0.15%, paid in BTC)
        assertThat(fill.positionQty()).isEqualTo("0.6997");
        OrderDto filled = exchange.orderByClientOrderId("c-1");
        assertThat(filled.status()).isEqualTo(OrderStatus.FILLED);
        assertThat(filled.filledQty()).isEqualTo("0.2");
        assertThat(filled.filledAvgPrice()).isEqualTo("96000");
        assertThat(filled.filledAt()).isNotNull();
        assertThat(exchange.account().cash()).isEqualTo("80800");
        assertThat(exchange.account().buyingPower()).isEqualTo("80800");
        assertThat(exchange.activities(Set.of("CFEE"), null, null, true, 100, null))
                .extracting(ActivityDto::qty, ActivityDto::symbol, ActivityDto::description)
                .containsExactly(
                        tuple("-0.000075", "BTCUSD", "Coin Pair Transaction Fee (Non USD)"),
                        tuple("-0.000225", "BTCUSD", "Coin Pair Transaction Fee (Non USD)"));
    }

    @Test
    void anIncomingOrderTakesLevelPricesAndTheRestFillsLater() {
        book(BTC, levels("96900", "1"), levels("97000", "0.1", "97100", "0.1", "97200", "1"));
        OrderDto accepted = exchange.placeOrder(limit("buy", "0.3", "97100", "gtc", "c-2"));

        assertThat(updates.eventNames()).containsExactly("pending_new", "new", "partial_fill", "partial_fill");
        assertThat(updates.events.get(2).price()).isEqualTo("97000");
        assertThat(updates.events.get(3).price()).isEqualTo("97100");
        OrderDto partial = exchange.order(accepted.id());
        assertThat(partial.status()).isEqualTo(OrderStatus.PARTIALLY_FILLED);
        assertThat(partial.filledQty()).isEqualTo("0.2");
        assertThat(partial.filledAvgPrice()).isEqualTo("97050");
        assertThat(exchange.orders("open", 50, false, null)).hasSize(1);

        book(BTC, levels("96900", "1"), levels("97050", "1"));

        assertThat(updates.eventNames()).containsExactly("pending_new", "new", "partial_fill", "partial_fill", "fill");
        assertThat(updates.events.get(4).price()).isEqualTo("97100");
        assertThat(exchange.order(accepted.id()).status()).isEqualTo(OrderStatus.FILLED);
        assertThat(exchange.orders("open", 50, false, null)).isEmpty();
        assertThat(exchange.orders("closed", 50, false, null)).hasSize(1);
        // 0.2 taker (0.25%) + 0.1 maker (0.15%): 0.0005 + 0.00015 BTC
        assertThat(exchange.positions().getFirst().qty()).isEqualTo("0.79935");
        assertThat(exchange.account().cash()).isEqualTo("70880");
    }

    @Test
    void liquidityTakenByAFillIsGoneUntilTheBookUpdatesIt() {
        book(BTC, levels("96900", "1"), levels("97000", "0.1"));
        exchange.placeOrder(limit("buy", "0.1", "97000", "gtc", "c-3"));
        exchange.placeOrder(limit("buy", "0.1", "97000", "gtc", "c-4"));

        assertThat(exchange.orderByClientOrderId("c-3").status()).isEqualTo(OrderStatus.FILLED);
        assertThat(exchange.orderByClientOrderId("c-4").status()).isEqualTo(OrderStatus.NEW);
        assertThat(exchange.latestOrderbooks(List.of(BTC)).get(BTC).a()).isEmpty();
    }

    @Test
    void marketIocCancelsWhatTheBookCannotFill() {
        book(BTC, levels("96900", "1"), levels("97000", "0.1"));
        OrderDto accepted = exchange.placeOrder(market("buy", "0.3", null, "ioc", "c-5"));

        assertThat(updates.eventNames()).containsExactly("pending_new", "new", "partial_fill", "canceled");
        OrderDto order = exchange.order(accepted.id());
        assertThat(order.status()).isEqualTo(OrderStatus.CANCELED);
        assertThat(order.filledQty()).isEqualTo("0.1");
        assertThat(order.canceledAt()).isNotNull();
        assertThat(exchange.account().buyingPower()).isEqualTo("90300");
    }

    @Test
    void marketGtcKeepsTakingLiquidityAsItAppears() {
        book(BTC, levels("96900", "1"), levels("97000", "0.1"));
        OrderDto accepted = exchange.placeOrder(market("buy", "0.2", null, "gtc", "c-6"));
        assertThat(exchange.order(accepted.id()).status()).isEqualTo(OrderStatus.PARTIALLY_FILLED);

        book(BTC, levels("96900", "1"), levels("97300", "1"));

        assertThat(updates.eventNames()).containsExactly("pending_new", "new", "partial_fill", "fill");
        // A market order is always the taker: the second fill is at the new ask.
        assertThat(updates.events.get(3).price()).isEqualTo("97300");
    }

    @Test
    void notionalMarketBuySpendsAtMostTheAmount() {
        book(BTC, levels("96900", "1"), levels("97000", "1"));
        OrderDto accepted = exchange.placeOrder(market("buy", null, "1000", "gtc", "c-7"));

        assertThat(accepted.qty()).isNull();
        assertThat(accepted.notional()).isEqualTo("1000");
        assertThat(updates.eventNames()).containsExactly("pending_new", "new", "fill");
        OrderDto order = exchange.order(accepted.id());
        // floor(1000 / 97000) to 0.0001 BTC
        assertThat(order.filledQty()).isEqualTo("0.0103");
        assertThat(exchange.account().cash()).isEqualTo("99000.9");
    }

    @Test
    void sellNeedsThePositionAndFillsAtTheLimitWhenTheBidRises() {
        assertThatThrownBy(() -> exchange.placeOrder(limit("sell", "1", "98000", "gtc", "s-1")))
                .isInstanceOfSatisfying(MockApiException.class, e -> {
                    assertThat(e.status()).isEqualTo(HttpStatus.FORBIDDEN);
                    assertThat(e.getMessage()).startsWith("insufficient balance for BTC");
                });
        exchange.placeOrder(limit("sell", "0.4", "98000", "gtc", "s-2"));
        assertThat(exchange.positions().getFirst().qtyAvailable()).isEqualTo("0.1");
        assertThatThrownBy(() -> exchange.placeOrder(limit("sell", "0.2", "98000", "gtc", "s-3")))
                .isInstanceOf(MockApiException.class);

        book(BTC, levels("98500", "1"), levels("98600", "1"));

        assertThat(exchange.orderByClientOrderId("s-2").status()).isEqualTo(OrderStatus.FILLED);
        assertThat(updates.events.getLast().price()).isEqualTo("98000");
        assertThat(updates.events.getLast().positionQty()).isEqualTo("0.1");
        // 0.4 * 98000 = 39200, minus the 0.15% maker fee in USD (58.8)
        assertThat(exchange.account().cash()).isEqualTo("139141.2");
        assertThat(exchange.activities(Set.of("CFEE"), null, null, true, 100, null))
                .singleElement()
                .satisfies(fee -> {
                    assertThat(fee.netAmount()).isEqualTo("-58.8");
                    assertThat(fee.qty()).isNull();
                });
    }

    @Test
    void limitOrdersThatCrossAnOwnOpenOrderAreRejectedAsWashTrades() {
        book(BTC, levels("96900", "1"), levels("97000", "1"));
        exchange.placeOrder(limit("sell", "0.0002", "99000", "gtc", "w-sell"));

        assertThatThrownBy(() -> exchange.placeOrder(limit("buy", "0.0002", "99000", "gtc", "w-buy")))
                .isInstanceOfSatisfying(MockApiException.class, e -> {
                    assertThat(e.status()).isEqualTo(HttpStatus.FORBIDDEN);
                    assertThat(e.getMessage()).isEqualTo("potential wash trade detected. use complex orders");
                });
        // Below the own sell (and below the market, so it rests): fine. A market buy is accepted too (P2-T09).
        exchange.placeOrder(limit("buy", "0.0002", "96000", "gtc", "w-below"));
        exchange.placeOrder(market("buy", null, "100", "gtc", "w-market"));
        assertThat(exchange.orderByClientOrderId("w-market").status()).isEqualTo(OrderStatus.FILLED);
        // The other way round: a sell at or under an own open buy.
        assertThatThrownBy(() -> exchange.placeOrder(limit("sell", "0.0002", "96000", "gtc", "w-sell2")))
                .isInstanceOf(MockApiException.class);
    }

    @Test
    void buysBelowTenDollarsAreRejected() {
        assertThatThrownBy(() -> exchange.placeOrder(limit("buy", "0.0001", "90000", "gtc", "small")))
                .isInstanceOfSatisfying(
                        MockApiException.class,
                        e -> assertThat(e.getMessage()).isEqualTo("cost basis must be >= minimal amount of order 10"));
        // The same size as a sell is accepted.
        exchange.placeOrder(limit("sell", "0.0001", "99000", "gtc", "small-sell"));
    }

    @Test
    void buyNeedsBuyingPower() {
        assertThatThrownBy(() -> exchange.placeOrder(limit("buy", "2", "97000", "gtc", "b-1")))
                .isInstanceOfSatisfying(MockApiException.class, e -> {
                    assertThat(e.status()).isEqualTo(HttpStatus.FORBIDDEN);
                    assertThat(e.code()).isEqualTo(40310000);
                    assertThat(e.getMessage())
                            .isEqualTo("insufficient balance for USD (requested: 194000, available: 100000)");
                });
        assertThat(exchange.orders("all", 50, false, null)).isEmpty();
    }

    @Test
    void cancelReleasesTheReservationOnce() {
        OrderDto accepted = exchange.placeOrder(limit("buy", "0.1", "90000", "gtc", "x-1"));
        assertThat(exchange.account().buyingPower()).isEqualTo("91000");

        exchange.cancelOrder(accepted.id());

        assertThat(updates.eventNames()).containsExactly("pending_new", "new", "canceled");
        assertThat(exchange.order(accepted.id()).status()).isEqualTo(OrderStatus.CANCELED);
        assertThat(exchange.account().buyingPower()).isEqualTo("100000");
        assertThatThrownBy(() -> exchange.cancelOrder(accepted.id()))
                .isInstanceOfSatisfying(
                        MockApiException.class,
                        e -> assertThat(e.status()).isEqualTo(HttpStatus.UNPROCESSABLE_CONTENT));
        assertThatThrownBy(() -> exchange.cancelOrder(UUID.randomUUID()))
                .isInstanceOfSatisfying(
                        MockApiException.class, e -> assertThat(e.status()).isEqualTo(HttpStatus.NOT_FOUND));
    }

    @Test
    void rejectsInvalidOrdersWith422() {
        book(BTC, levels("96900", "1"), levels("97000", "1"));
        assertRejected(limit("buy", "0.00005", "97000", "gtc", null), "qty must be >= 0.0001");
        assertRejected(limit("buy", "0.00015", "97000", "gtc", null), "qty must be a multiple of 0.0001");
        assertRejected(limit("buy", "0.1", "97000.5", "gtc", null), "invalid limit_price 97000.5");
        assertRejected(limit("buy", "0.1", null, "gtc", null), "limit_price is required for limit orders");
        assertRejected(market("buy", "0.1", "100", "gtc", null), "qty or notional is required, but not both");
        assertRejected(limit("buy", "0.1", "97000", "day", null), "invalid time_in_force day");
        assertRejected(
                new PlaceOrderBody(BTC, "buy", "stop_limit", "gtc", BigDecimal.ONE, null, null, null, null),
                "invalid type stop_limit");
        assertRejected(
                new PlaceOrderBody(
                        BTC, "buy", "limit", "gtc", BigDecimal.ONE, null, BigDecimal.TEN, BigDecimal.TEN, null),
                "stop_price is not supported");
        assertRejected(limit("buy", "0.1", "97000", "gtc", "x".repeat(129)), "client_order_id must be 1 to 128");
        assertRejected(
                new PlaceOrderBody("XYZ/USD", "buy", "limit", "gtc", BigDecimal.ONE, null, BigDecimal.ONE, null, null),
                "asset XYZ/USD not found");
        assertRejected(withSymbol(market("buy", "0.1", null, "gtc", null), "SOL/USD"), "no market data for SOL/USD");

        exchange.placeOrder(limit("buy", "0.1", "90000", "gtc", "dup"));
        assertRejected(limit("buy", "0.1", "90000", "gtc", "dup"), "client_order_id must be unique");
        assertThat(exchange.orders("all", 50, false, null)).hasSize(1);
    }

    @Test
    void acceptsTheSymbolWithoutSlash() {
        OrderDto accepted = exchange.placeOrder(withSymbol(limit("buy", "0.1", "90000", "gtc", null), "BTCUSD"));
        assertThat(accepted.symbol()).isEqualTo(BTC);
        assertThat(accepted.clientOrderId()).isNotBlank();
        assertThat(exchange.asset("BTC-USD").symbol()).isEqualTo(BTC);
        assertThat(exchange.asset("276e2673-764b-4ab6-a611-caf665ca6340").symbol())
                .isEqualTo(BTC);
    }

    @Test
    void resetRestoresTheInitialState() {
        book(BTC, levels("96900", "1"), levels("97000", "1"));
        OrderDto filled = exchange.placeOrder(market("buy", "0.1", null, "gtc", "r-1"));
        exchange.placeOrder(limit("buy", "0.1", "90000", "gtc", "r-2"));

        exchange.reset();

        assertThat(exchange.account().cash()).isEqualTo("100000");
        assertThat(exchange.account().buyingPower()).isEqualTo("100000");
        assertThat(exchange.positions()).hasSize(2);
        assertThat(exchange.orders("all", 500, false, null)).isEmpty();
        assertThat(exchange.activities(null, null, null, false, 100, null)).isEmpty();
        assertThat(exchange.latestOrderbooks(List.of(BTC))).isEmpty();
        assertThatThrownBy(() -> exchange.order(filled.id())).isInstanceOf(MockApiException.class);
        // The client order IDs can be used again.
        exchange.placeOrder(limit("buy", "0.1", "90000", "gtc", "r-1"));
    }

    @Test
    void activitiesArePagedNewestFirst() {
        book(BTC, levels("96900", "1"), levels("97000", "0.1", "97100", "0.1", "97200", "0.1"));
        exchange.placeOrder(market("buy", "0.3", null, "gtc", "p-1"));

        List<ActivityDto> first = exchange.activities(Set.of("FILL"), null, null, false, 2, null);
        assertThat(first).extracting(ActivityDto::price).containsExactly("97200", "97100");
        assertThat(first.getFirst().type()).isEqualTo("fill");
        assertThat(first.getFirst().leavesQty()).isEqualTo("0");
        assertThat(first.getFirst().cumQty()).isEqualTo("0.3");
        List<ActivityDto> second = exchange.activities(
                Set.of("FILL"), null, null, false, 2, first.getLast().id());
        assertThat(second).extracting(ActivityDto::price).containsExactly("97000");
        assertThat(second.getFirst().type()).isEqualTo("partial_fill");
        assertThat(exchange.activities(null, null, null, false, 100, null)).hasSize(6);
        assertThat(exchange.activities(null, Instant.now().plusSeconds(60), null, false, 100, null))
                .isEmpty();
    }

    // ---- market data ----

    @Test
    void appliesOrderbookSnapshotsAndUpdates() {
        exchange.onMarketData(List.of(
                message("{\"T\":\"o\",\"S\":\"BTC/USD\",\"t\":\"2026-12-02T09:30:00.1Z\",\"r\":true,"
                        + "\"b\":[{\"p\":97000.5,\"s\":0.8},{\"p\":96999,\"s\":1}],\"a\":[{\"p\":97001,\"s\":0.4}]}"),
                message("{\"T\":\"o\",\"S\":\"BTC/USD\",\"t\":\"2026-12-02T09:30:00.2Z\","
                        + "\"b\":[{\"p\":97000.5,\"s\":0}],\"a\":[{\"p\":97002,\"s\":0.10}]}"),
                message("{\"T\":\"q\",\"S\":\"BTC/USD\",\"t\":\"2026-12-02T09:30:00.3Z\","
                        + "\"bp\":96999,\"bs\":1,\"ap\":97001,\"as\":0.4}")));

        OrderbookDto book = exchange.latestOrderbooks(List.of(BTC, "ETH/USD")).get(BTC);
        assertThat(book.b()).containsExactly(new PriceLevelDto(new BigDecimal("96999"), BigDecimal.ONE));
        assertThat(book.a())
                .extracting(PriceLevelDto::p)
                .containsExactly(new BigDecimal("97001"), new BigDecimal("97002"));
        assertThat(book.t()).isEqualTo(Instant.parse("2026-12-02T09:30:00.2Z"));
        assertThat(exchange.latestOrderbooks(List.of("ETH/USD"))).isEmpty();
        assertThat(exchange.latestQuotes(List.of(BTC)).get(BTC).askSize()).isEqualByComparingTo("0.4");
        ObjectNode snapshot = exchange.orderbookSnapshot(BTC);
        assertThat(snapshot).isNotNull();
        assertThat(snapshot.path("r").asBoolean()).isTrue();
        assertThat(snapshot.path("a").get(1).path("s").decimalValue()).isEqualTo(new BigDecimal("0.10"));
    }

    @Test
    void servesReplayedBarsInPages() {
        for (int minute = 0; minute < 3; minute++) {
            exchange.onMarketData(List.of(message("{\"T\":\"b\",\"S\":\"BTC/USD\",\"t\":\"2026-12-02T09:3" + minute
                    + ":00Z\",\"o\":97000,\"h\":97010.5,\"l\":96990,\"c\":97005,\"v\":1.25,\"n\":12,\"vw\":97001.1}")));
        }

        BarsResponse first = exchange.bars(List.of(BTC), "1Min", null, null, 2, true, null);
        assertThat(first.bars().get(BTC))
                .extracting(b -> b.t().toString())
                .containsExactly("2026-12-02T09:30:00Z", "2026-12-02T09:31:00Z");
        assertThat(first.bars().get(BTC).getFirst().h()).isEqualByComparingTo("97010.5");
        assertThat(first.nextPageToken()).isNotNull();
        BarsResponse second = exchange.bars(List.of(BTC), "1Min", null, null, 2, true, first.nextPageToken());
        assertThat(second.bars().get(BTC)).hasSize(1);
        assertThat(second.nextPageToken()).isNull();
        assertThat(exchange.bars(List.of(BTC), "1Min", Instant.parse("2026-12-02T09:31:00Z"), null, 10, true, null)
                        .bars()
                        .get(BTC))
                .hasSize(2);
        assertThatThrownBy(() -> exchange.bars(List.of(BTC), "1Hour", null, null, 10, true, null))
                .isInstanceOf(MockApiException.class);
    }

    @Test
    void setOrderbookReturnsTheSnapshotAndQuoteMessages() {
        List<ObjectNode> messages = book(BTC, levels("97000", "1"), levels("97010", "0.5"));
        assertThat(messages).extracting(m -> m.path("T").asString()).containsExactly("o", "q");
        assertThat(messages.get(1).path("ap").decimalValue()).isEqualByComparingTo("97010");
        assertThat(exchange.latestQuotes(List.of(BTC))).containsKey(BTC);
        assertThat(exchange.orderbookSymbols()).containsExactly(BTC);
    }

    // ---- helpers ----

    private void assertRejected(PlaceOrderBody body, String message) {
        assertThatThrownBy(() -> exchange.placeOrder(body)).isInstanceOfSatisfying(MockApiException.class, e -> {
            assertThat(e.status()).isEqualTo(HttpStatus.UNPROCESSABLE_CONTENT);
            assertThat(e.code()).isEqualTo(42210000);
            assertThat(e.getMessage()).startsWith(message);
        });
    }

    private List<ObjectNode> book(String symbol, List<PriceLevelDto> bids, List<PriceLevelDto> asks) {
        return exchange.setOrderbook(new SetOrderbookRequest(symbol, bids, asks));
    }

    private static List<PriceLevelDto> levels(String... priceSize) {
        List<PriceLevelDto> levels = new java.util.ArrayList<>();
        for (int i = 0; i < priceSize.length; i += 2) {
            levels.add(new PriceLevelDto(new BigDecimal(priceSize[i]), new BigDecimal(priceSize[i + 1])));
        }
        return levels;
    }

    private static ObjectNode message(String json) {
        return (ObjectNode) MockJson.MAPPER.readTree(json);
    }

    private static PlaceOrderBody limit(
            String side, String qty, @Nullable String limitPrice, String tif, @Nullable String clientOrderId) {
        return new PlaceOrderBody(
                BTC,
                side,
                "limit",
                tif,
                new BigDecimal(qty),
                null,
                limitPrice == null ? null : new BigDecimal(limitPrice),
                null,
                clientOrderId);
    }

    private static PlaceOrderBody market(
            String side, @Nullable String qty, @Nullable String notional, String tif, @Nullable String clientOrderId) {
        return new PlaceOrderBody(
                BTC,
                side,
                "market",
                tif,
                qty == null ? null : new BigDecimal(qty),
                notional == null ? null : new BigDecimal(notional),
                null,
                null,
                clientOrderId);
    }

    private static PlaceOrderBody withSymbol(PlaceOrderBody body, String symbol) {
        return new PlaceOrderBody(
                symbol,
                body.side(),
                body.type(),
                body.timeInForce(),
                body.qty(),
                body.notional(),
                body.limitPrice(),
                body.stopPrice(),
                body.clientOrderId());
    }
}
