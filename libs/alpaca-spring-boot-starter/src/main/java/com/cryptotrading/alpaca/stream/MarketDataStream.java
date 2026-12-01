package com.cryptotrading.alpaca.stream;

import com.cryptotrading.alpaca.client.AlpacaJson;
import com.cryptotrading.alpaca.config.AlpacaProperties;
import com.cryptotrading.alpaca.model.Symbol;
import com.cryptotrading.alpaca.model.stream.MinuteBar;
import com.cryptotrading.alpaca.model.stream.OrderbookUpdate;
import com.cryptotrading.alpaca.model.stream.QuoteTick;
import com.cryptotrading.alpaca.model.stream.TradeTick;
import io.micrometer.core.instrument.MeterRegistry;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Alpaca's crypto market data stream ({@code alpaca.market-data-stream-url}, v1beta3). Protocol: the server
 * sends {@code connected}; the client sends {@code {"action":"auth",...}}; after {@code authenticated} it
 * subscribes trades, quotes, order books and minute bars of the wanted symbols. Messages are JSON arrays.
 *
 * <p>{@link #setSymbols(Collection)} may be called at any time: while connected only the difference is
 * sent ({@code unsubscribe} for removed, {@code subscribe} for added symbols); after a reconnect the whole
 * set is subscribed again. Errors from the server ({@code T = "error"}) during authentication (401, 402,
 * 403, 404, 406) and internal errors (500) reconnect; subscription errors (400, 405, 409, 410) are logged.
 *
 * <p>Only one connection per key is allowed (design.md A1): only the market-data Leader starts this stream.
 */
public class MarketDataStream extends AlpacaStream {

    public static final String NAME = "market-data";

    /** The channels subscribed for every symbol (design.md 5.2.3). */
    public static final List<String> CHANNELS = List.of("trades", "quotes", "orderbooks", "bars");

    private static final Logger log = LoggerFactory.getLogger(MarketDataStream.class);
    private static final Set<Integer> RECONNECT_CODES = Set.of(401, 402, 403, 404, 406, 500);
    private static final DateTimeFormatter FILE_TIME =
            DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(ZoneOffset.UTC);

    private final JsonMapper mapper = AlpacaJson.mapper();
    private final List<MarketDataListener> listeners = new CopyOnWriteArrayList<>();
    private final Object subscriptionLock = new Object();

    // Guarded by subscriptionLock.
    private Set<String> symbols = new LinkedHashSet<>();
    private @Nullable Connection ready;

    private volatile Map<String, List<String>> confirmed = Map.of();
    private volatile @Nullable MarketDataRecorder recorder;

    public MarketDataStream(AlpacaProperties properties, @Nullable MeterRegistry meterRegistry) {
        super(NAME, properties.getMarketDataStreamUrl(), properties, meterRegistry);
    }

    public void addListener(MarketDataListener listener) {
        listeners.add(listener);
    }

    public void removeListener(MarketDataListener listener) {
        listeners.remove(listener);
    }

    /** The wanted symbols; sends only the difference when connected. */
    public void setSymbols(Collection<Symbol> wanted) {
        synchronized (subscriptionLock) {
            Set<String> next = new LinkedHashSet<>();
            wanted.forEach(symbol -> next.add(symbol.value()));
            List<String> added = new ArrayList<>(next);
            added.removeAll(symbols);
            List<String> removed = new ArrayList<>(symbols);
            removed.removeAll(next);
            symbols = next;
            Connection connection = ready;
            if (connection != null) {
                if (!removed.isEmpty()) {
                    send(connection, "unsubscribe", removed);
                }
                if (!added.isEmpty()) {
                    send(connection, "subscribe", added);
                }
            }
        }
    }

    public Set<Symbol> symbols() {
        synchronized (subscriptionLock) {
            Set<Symbol> result = new LinkedHashSet<>();
            symbols.forEach(symbol -> result.add(Symbol.parse(symbol)));
            return result;
        }
    }

    /** The subscriptions the server last confirmed, by channel; empty while not connected. */
    public Map<String, List<String>> confirmedSubscriptions() {
        return confirmed;
    }

    // ---- recording ----

    /** Records every received message to {@code file} until {@link #stopRecording()} or {@link #stop()}. */
    public void startRecording(Path file) throws IOException {
        MarketDataRecorder previous = recorder;
        recorder = new MarketDataRecorder(file);
        if (previous != null) {
            previous.close();
        }
        log.info("Recording market data to {}", file);
    }

    public void stopRecording() {
        MarketDataRecorder current = recorder;
        recorder = null;
        if (current != null) {
            current.close();
        }
    }

    public @Nullable Path recordingFile() {
        MarketDataRecorder current = recorder;
        return current == null ? null : current.file();
    }

    @Override
    protected void onStart() {
        AlpacaProperties.Recording recording = properties().getRecording();
        if (recording.isEnabled()) {
            Path file =
                    recording.getDirectory().resolve("market-data-" + FILE_TIME.format(Instant.now()) + ".jsonl.gz");
            try {
                startRecording(file);
            } catch (IOException e) {
                log.error("Cannot record market data to {}: {}", file, e.toString());
            }
        }
    }

    @Override
    protected void onStop() {
        stopRecording();
    }

    // ---- protocol ----

    @Override
    protected void onOpen(Connection connection) {
        // The server speaks first ("connected").
    }

    @Override
    protected void onDisconnected() {
        synchronized (subscriptionLock) {
            ready = null;
        }
        confirmed = Map.of();
    }

    @Override
    protected void onMessage(Connection connection, String message) {
        MarketDataRecorder current = recorder;
        if (current != null) {
            current.record(Instant.now(), message);
        }
        JsonNode root = mapper.readTree(message);
        if (root.isArray()) {
            for (JsonNode item : root) {
                handle(connection, item);
            }
        } else {
            handle(connection, root);
        }
    }

    private void handle(Connection connection, JsonNode message) {
        String type = message.path("T").asString("");
        switch (type) {
            case "t" -> dispatch("trade", message, TradeTick.class, (listener, trade) -> listener.onTrade(trade));
            case "q" -> dispatch("quote", message, QuoteTick.class, (listener, quote) -> listener.onQuote(quote));
            case "o" ->
                dispatch("orderbook", message, OrderbookUpdate.class, (listener, book) -> listener.onOrderbook(book));
            case "b" -> dispatch("bar", message, MinuteBar.class, (listener, bar) -> listener.onBar(bar));
            case "success" -> onSuccess(connection, message.path("msg").asString(""));
            case "subscription" -> onSubscription(message);
            case "error" ->
                onError(
                        connection,
                        message.path("code").asInt(0),
                        message.path("msg").asString(""));
            default -> {
                countMessage("other");
                log.debug("Ignored market data message of type '{}'", type);
            }
        }
    }

    private void onSuccess(Connection connection, String status) {
        countMessage("control");
        if ("connected".equals(status)) {
            Map<String, String> auth = new LinkedHashMap<>();
            auth.put("action", "auth");
            auth.put("key", Objects.requireNonNullElse(properties().getKeyId(), ""));
            auth.put("secret", Objects.requireNonNullElse(properties().getSecretKey(), ""));
            connection.send(mapper.writeValueAsString(auth));
        } else if ("authenticated".equals(status)) {
            synchronized (subscriptionLock) {
                ready = connection;
                if (!symbols.isEmpty()) {
                    send(connection, "subscribe", new ArrayList<>(symbols));
                }
            }
            connected(connection);
            listeners.forEach(listener -> notify(listener, MarketDataListener::onConnected));
        }
    }

    private void onSubscription(JsonNode message) {
        countMessage("control");
        Map<String, List<String>> current = new LinkedHashMap<>();
        for (String channel : CHANNELS) {
            List<String> channelSymbols = new ArrayList<>();
            message.path(channel).forEach(symbol -> channelSymbols.add(symbol.asString()));
            current.put(channel, List.copyOf(channelSymbols));
        }
        confirmed = Map.copyOf(current);
        log.info("Alpaca market data subscriptions: {}", current);
    }

    private void onError(Connection connection, int code, String text) {
        countMessage("error");
        log.error("Alpaca market data stream error {}: {}", code, text);
        if (RECONNECT_CODES.contains(code)) {
            reconnect(connection, code == 402 ? "auth_failed" : "server_error", code + " " + text);
        }
    }

    private void send(Connection connection, String action, List<String> changed) {
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("action", action);
        CHANNELS.forEach(channel -> request.put(channel, changed));
        connection.send(mapper.writeValueAsString(request));
        log.info("Alpaca market data {}: {}", action, changed);
    }

    private <T> void dispatch(
            String type,
            JsonNode message,
            Class<T> recordType,
            java.util.function.BiConsumer<MarketDataListener, T> call) {
        countMessage(type);
        T value = mapper.treeToValue(message, recordType);
        listeners.forEach(listener -> notify(listener, l -> call.accept(l, value)));
    }

    private static void notify(MarketDataListener listener, Consumer<MarketDataListener> call) {
        try {
            call.accept(listener);
        } catch (RuntimeException e) {
            log.warn("Market data listener {} failed: {}", listener, e.toString());
        }
    }
}
