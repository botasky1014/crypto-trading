package com.cryptotrading.alpacaprobe.service.impl;

import com.cryptotrading.alpaca.client.AlpacaMarketDataApi;
import com.cryptotrading.alpaca.client.AlpacaTradingApi;
import com.cryptotrading.alpaca.config.AlpacaProperties;
import com.cryptotrading.alpaca.model.Symbol;
import com.cryptotrading.alpaca.model.marketdata.Orderbook;
import com.cryptotrading.alpaca.model.marketdata.Quote;
import com.cryptotrading.alpaca.model.trading.Account;
import com.cryptotrading.alpaca.model.trading.Activity;
import com.cryptotrading.alpaca.model.trading.Asset;
import com.cryptotrading.alpaca.model.trading.Order;
import com.cryptotrading.alpaca.model.trading.PlaceOrderRequest;
import com.cryptotrading.alpaca.model.trading.Position;
import com.cryptotrading.alpaca.stream.AlpacaStream;
import com.cryptotrading.alpaca.stream.MarketDataListener;
import com.cryptotrading.alpaca.stream.MarketDataStream;
import com.cryptotrading.alpaca.stream.StreamState;
import com.cryptotrading.alpaca.stream.TradeUpdateListener;
import com.cryptotrading.alpaca.stream.TradeUpdatesStream;
import com.cryptotrading.alpacaprobe.config.ProbeTarget;
import com.cryptotrading.alpacaprobe.service.ProbeService;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;

/**
 * Thin layer over the starter. No rate limiter: the probe sends a handful of requests by hand and runs
 * without Redis (the services use {@code AlpacaRateLimiter}).
 */
@Service
public class ProbeServiceImpl implements ProbeService {

    private final ProbeTarget target;
    private final AlpacaProperties properties;
    private final AlpacaTradingApi trading;
    private final AlpacaMarketDataApi marketData;
    private final MarketDataStream marketDataStream;
    private final TradeUpdatesStream tradeUpdatesStream;

    public ProbeServiceImpl(
            ProbeTarget target,
            AlpacaProperties properties,
            AlpacaTradingApi trading,
            AlpacaMarketDataApi marketData,
            MarketDataStream marketDataStream,
            TradeUpdatesStream tradeUpdatesStream) {
        this.target = target;
        this.properties = properties;
        this.trading = trading;
        this.marketData = marketData;
        this.marketDataStream = marketDataStream;
        this.tradeUpdatesStream = tradeUpdatesStream;
    }

    @Override
    public String targetDescription() {
        return target.value() + " (trading " + properties.getTradingUrl() + ", data " + properties.getDataUrl()
                + ", key " + masked(properties.getKeyId()) + ")";
    }

    /** The first four characters of the key ID, enough to tell keys apart. */
    static String masked(@Nullable String keyId) {
        if (keyId == null || keyId.isBlank()) {
            return "not set";
        }
        return keyId.substring(0, Math.min(4, keyId.length())) + "****";
    }

    @Override
    public boolean isPaper() {
        return target == ProbeTarget.PAPER;
    }

    @Override
    public Account account() {
        return trading.getAccount();
    }

    @Override
    public List<Asset> assets(Collection<Symbol> symbols) {
        if (symbols.isEmpty()) {
            return trading.listCryptoAssets();
        }
        return symbols.stream().map(trading::getAsset).toList();
    }

    @Override
    public @Nullable Quote quote(Symbol symbol) {
        return marketData.getLatestQuotes(List.of(symbol)).quotes().get(symbol.value());
    }

    @Override
    public @Nullable Orderbook orderbook(Symbol symbol) {
        return marketData.getLatestOrderbooks(List.of(symbol)).orderbooks().get(symbol.value());
    }

    @Override
    public Order placeOrder(PlaceOrderRequest request) {
        return trading.placeOrder(request);
    }

    @Override
    public Order orderByClientOrderId(String clientOrderId) {
        return trading.getOrderByClientOrderId(clientOrderId);
    }

    @Override
    public void cancelOrder(UUID orderId) {
        trading.cancelOrder(orderId);
    }

    @Override
    public List<Order> openOrders() {
        return trading.listOpenOrders();
    }

    @Override
    public List<Position> positions() {
        return trading.listPositions();
    }

    @Override
    public List<Activity> activities(String type, @Nullable Instant after) {
        return trading.listActivities(type, after, null, null);
    }

    @Override
    public StreamResult streamMarketData(Collection<Symbol> symbols, Duration duration, MarketDataListener listener)
            throws InterruptedException {
        marketDataStream.addListener(listener);
        try {
            marketDataStream.setSymbols(Set.copyOf(symbols));
            return run(marketDataStream, duration, () -> "confirmed " + marketDataStream.confirmedSubscriptions());
        } finally {
            marketDataStream.removeListener(listener);
        }
    }

    @Override
    public StreamResult streamTradeUpdates(Duration duration, TradeUpdateListener listener)
            throws InterruptedException {
        tradeUpdatesStream.addListener(listener);
        try {
            return run(tradeUpdatesStream, duration, () -> "listening to trade_updates");
        } finally {
            tradeUpdatesStream.removeListener(listener);
        }
    }

    @Override
    public StreamResult record(Collection<Symbol> symbols, Duration duration, Path file, MarketDataListener listener)
            throws IOException, InterruptedException {
        marketDataStream.startRecording(file);
        try {
            return streamMarketData(symbols, duration, listener);
        } finally {
            marketDataStream.stopRecording();
        }
    }

    @Override
    public RateLimitInfo rateLimit(boolean marketData) throws IOException, InterruptedException {
        URI uri = marketData
                ? URI.create(properties.getDataUrl() + "/v1beta3/crypto/us/latest/quotes?symbols=BTC%2FUSD")
                : URI.create(properties.getTradingUrl() + "/v2/account");
        HttpRequest request = HttpRequest.newBuilder(uri)
                .timeout(Duration.ofSeconds(10))
                .header("APCA-API-KEY-ID", Objects.requireNonNullElse(properties.getKeyId(), ""))
                .header("APCA-API-SECRET-KEY", Objects.requireNonNullElse(properties.getSecretKey(), ""))
                .GET()
                .build();
        HttpResponse<Void> response;
        try (HttpClient client =
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()) {
            response = client.send(request, HttpResponse.BodyHandlers.discarding());
        }
        Map<String, List<String>> headers = new TreeMap<>();
        response.headers().map().forEach((name, values) -> {
            String lower = name.toLowerCase(Locale.ROOT);
            if (lower.contains("ratelimit") || lower.contains("rate-limit") || lower.equals("retry-after")) {
                headers.put(lower, values);
            }
        });
        return new RateLimitInfo("GET " + uri, response.statusCode(), headers);
    }

    /** Starts the stream, keeps it for the duration and stops it; the connection state is sampled on the way. */
    private static StreamResult run(AlpacaStream stream, Duration duration, java.util.function.Supplier<String> detail)
            throws InterruptedException {
        boolean connected = false;
        stream.start();
        try {
            long end = System.nanoTime() + duration.toNanos();
            while (System.nanoTime() < end) {
                connected |= stream.state() == StreamState.CONNECTED;
                Thread.sleep(Math.min(100, Math.max(1, (end - System.nanoTime()) / 1_000_000)));
            }
            connected |= stream.state() == StreamState.CONNECTED;
            return new StreamResult(connected, stream.state().name(), stream.lastError(), detail.get());
        } finally {
            stream.stop();
        }
    }
}
