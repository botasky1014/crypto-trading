package com.cryptotrading.alpacaprobe.service;

import com.cryptotrading.alpaca.model.Symbol;
import com.cryptotrading.alpaca.model.marketdata.Orderbook;
import com.cryptotrading.alpaca.model.marketdata.Quote;
import com.cryptotrading.alpaca.model.trading.Account;
import com.cryptotrading.alpaca.model.trading.Activity;
import com.cryptotrading.alpaca.model.trading.Asset;
import com.cryptotrading.alpaca.model.trading.Order;
import com.cryptotrading.alpaca.model.trading.PlaceOrderRequest;
import com.cryptotrading.alpaca.model.trading.Position;
import com.cryptotrading.alpaca.stream.MarketDataListener;
import com.cryptotrading.alpaca.stream.TradeUpdateListener;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** Everything the probe does with Alpaca (or alpaca-mock), through the starter's clients and streams. */
public interface ProbeService {

    /** {@code paper} or {@code mock}, and the endpoints in use. */
    String targetDescription();

    boolean isPaper();

    Account account();

    /** All crypto assets when {@code symbols} is empty. */
    List<Asset> assets(Collection<Symbol> symbols);

    @Nullable
    Quote quote(Symbol symbol);

    @Nullable
    Orderbook orderbook(Symbol symbol);

    Order placeOrder(PlaceOrderRequest request);

    Order orderByClientOrderId(String clientOrderId);

    void cancelOrder(UUID orderId);

    List<Order> openOrders();

    List<Position> positions();

    List<Activity> activities(String type, @Nullable Instant after);

    /**
     * Subscribes to the symbols and passes every message to the listener for the given time. Returns the
     * subscriptions the server confirmed.
     */
    StreamResult streamMarketData(Collection<Symbol> symbols, Duration duration, MarketDataListener listener)
            throws InterruptedException;

    StreamResult streamTradeUpdates(Duration duration, TradeUpdateListener listener) throws InterruptedException;

    /** Records the market data stream to a file in the replay format (docs/alpaca-mock/replay-format.md). */
    StreamResult record(Collection<Symbol> symbols, Duration duration, Path file, MarketDataListener listener)
            throws IOException, InterruptedException;

    /**
     * Sends one GET to the trading API ({@code /v2/account}) or the market data API (latest BTC/USD quote)
     * and returns the HTTP status and the rate limit headers of the response (A3). Read-only.
     */
    RateLimitInfo rateLimit(boolean marketData) throws IOException, InterruptedException;

    record RateLimitInfo(String request, int status, java.util.Map<String, List<String>> headers) {}

    /** How a stream session went. */
    record StreamResult(
            boolean connected, String finalState, @Nullable String lastError, String detail) {}
}
