package com.cryptotrading.alpacamock.service;

import com.cryptotrading.alpacamock.model.dto.AccountDto;
import com.cryptotrading.alpacamock.model.dto.ActivityDto;
import com.cryptotrading.alpacamock.model.dto.AssetDto;
import com.cryptotrading.alpacamock.model.dto.BarsResponse;
import com.cryptotrading.alpacamock.model.dto.OrderDto;
import com.cryptotrading.alpacamock.model.dto.OrderbookDto;
import com.cryptotrading.alpacamock.model.dto.PlaceOrderBody;
import com.cryptotrading.alpacamock.model.dto.PositionDto;
import com.cryptotrading.alpacamock.model.dto.QuoteDto;
import com.cryptotrading.alpacamock.model.dto.SetOrderbookRequest;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.node.ObjectNode;

/**
 * The simulated exchange: market state (order books, quotes, bars from the replay or the admin API), the
 * account, orders and the matching engine. All state is in memory; every method is atomic.
 */
public interface ExchangeService {

    // ---- Trading API ----

    AccountDto account();

    List<AssetDto> assets(@Nullable String status);

    /** By symbol ({@code BTC/USD}, {@code BTCUSD}, {@code BTC-USD}) or asset ID. */
    AssetDto asset(String symbolOrId);

    /** Accepts the order (status {@code pending_new} in the response) and matches it right away. */
    OrderDto placeOrder(PlaceOrderBody body);

    OrderDto order(UUID id);

    OrderDto orderByClientOrderId(String clientOrderId);

    void cancelOrder(UUID id);

    /** Orders by status: {@code open}, {@code closed} or {@code all}. */
    List<OrderDto> orders(String status, int limit, boolean ascending, @Nullable Set<String> symbols);

    List<PositionDto> positions();

    /** Account activities of the given types (null: all types), as Alpaca pages them. */
    List<ActivityDto> activities(
            @Nullable Set<String> types,
            @Nullable Instant after,
            @Nullable Instant until,
            boolean ascending,
            int pageSize,
            @Nullable String pageToken);

    // ---- Market data ----

    /**
     * Applies data messages ({@code T} = t, q, o, b) to the market state and matches open orders against the
     * changed order books.
     */
    void onMarketData(List<ObjectNode> messages);

    /** Replaces one order book; returns the messages (orderbook snapshot and quote) to send to subscribers. */
    List<ObjectNode> setOrderbook(SetOrderbookRequest request);

    /** The current book as an {@code o} message with {@code r: true}, or null without data. */
    @Nullable
    ObjectNode orderbookSnapshot(String symbol);

    /** Symbols that have an order book. */
    Set<String> orderbookSymbols();

    Map<String, OrderbookDto> latestOrderbooks(Collection<String> symbols);

    Map<String, QuoteDto> latestQuotes(Collection<String> symbols);

    BarsResponse bars(
            Collection<String> symbols,
            String timeframe,
            @Nullable Instant start,
            @Nullable Instant end,
            int limit,
            boolean ascending,
            @Nullable String pageToken);

    /** Back to the configured initial account; orders, activities and market data are cleared. */
    void reset();
}
