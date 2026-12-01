package com.cryptotrading.alpaca.stream;

import com.cryptotrading.alpaca.client.AlpacaJson;
import com.cryptotrading.alpaca.config.AlpacaProperties;
import com.cryptotrading.alpaca.model.stream.TradeUpdate;
import com.cryptotrading.alpaca.model.stream.TradeUpdateEvent;
import com.cryptotrading.alpaca.model.trading.Order;
import io.micrometer.core.instrument.MeterRegistry;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Trade updates of the platform account ({@code alpaca.trade-updates-stream-url}). Protocol: the client
 * sends {@code {"action":"auth",...}}; on {@code authorization / authorized} it sends {@code listen} for
 * {@code trade_updates}; the stream is connected when the server confirms with {@code listening}. The
 * paper endpoint sends binary frames (JSON inside).
 *
 * <p>Every {@code trade_updates} message becomes a {@link TradeUpdate}. An event type that is not documented
 * becomes {@link TradeUpdateEvent#UNRECOGNIZED} and is logged with the raw message; it is still delivered.
 *
 * <p>Only one connection per account (design.md A2, 5.3.5): only the order Leader starts this stream.
 */
public class TradeUpdatesStream extends AlpacaStream {

    public static final String NAME = "trade-updates";

    private static final Logger log = LoggerFactory.getLogger(TradeUpdatesStream.class);
    private static final String TRADE_UPDATES = "trade_updates";

    private final JsonMapper mapper = AlpacaJson.mapper();
    private final List<TradeUpdateListener> listeners = new CopyOnWriteArrayList<>();

    public TradeUpdatesStream(AlpacaProperties properties, @Nullable MeterRegistry meterRegistry) {
        super(NAME, properties.getTradeUpdatesStreamUrl(), properties, meterRegistry);
    }

    public void addListener(TradeUpdateListener listener) {
        listeners.add(listener);
    }

    public void removeListener(TradeUpdateListener listener) {
        listeners.remove(listener);
    }

    @Override
    protected void onOpen(Connection connection) {
        Map<String, String> auth = new LinkedHashMap<>();
        auth.put("action", "auth");
        auth.put("key", Objects.requireNonNullElse(properties().getKeyId(), ""));
        auth.put("secret", Objects.requireNonNullElse(properties().getSecretKey(), ""));
        connection.send(mapper.writeValueAsString(auth));
    }

    @Override
    protected void onMessage(Connection connection, String message) {
        JsonNode root = mapper.readTree(message);
        String stream = root.path("stream").asString("");
        JsonNode data = root.path("data");
        switch (stream) {
            case TRADE_UPDATES -> onTradeUpdate(data, message);
            case "authorization" -> onAuthorization(connection, data);
            case "listening" -> onListening(connection, data);
            default -> {
                if ("error".equals(root.path("action").asString(""))) {
                    countMessage("error");
                    log.error(
                            "Alpaca trade updates stream error: {}",
                            data.path("error_message").asString(""));
                } else {
                    countMessage("other");
                    log.debug("Ignored trade updates message: {}", message);
                }
            }
        }
    }

    private void onAuthorization(Connection connection, JsonNode data) {
        countMessage("control");
        String status = data.path("status").asString("");
        if ("authorized".equals(status)) {
            Map<String, Object> listen = new LinkedHashMap<>();
            listen.put("action", "listen");
            listen.put("data", Map.of("streams", List.of(TRADE_UPDATES)));
            connection.send(mapper.writeValueAsString(listen));
        } else {
            reconnect(
                    connection,
                    "auth_failed",
                    status + " (" + data.path("action").asString("") + ")");
        }
    }

    private void onListening(Connection connection, JsonNode data) {
        countMessage("control");
        boolean listening = false;
        for (JsonNode stream : data.path("streams")) {
            listening |= TRADE_UPDATES.equals(stream.asString());
        }
        if (listening) {
            connected(connection);
        } else {
            reconnect(connection, "server_error", "trade_updates is not in the listening streams");
        }
    }

    private void onTradeUpdate(JsonNode data, String raw) {
        String eventName = data.path("event").asString("");
        TradeUpdateEvent event = TradeUpdateEvent.of(eventName);
        countMessage(
                event == TradeUpdateEvent.UNRECOGNIZED
                        ? "unrecognized"
                        : event.name().toLowerCase(Locale.ROOT));
        if (event == TradeUpdateEvent.UNRECOGNIZED) {
            log.warn("Unknown trade update event '{}': {}", eventName, raw);
        }
        Order order = null;
        try {
            if (data.path("order").isObject()) {
                order = mapper.treeToValue(data.path("order"), Order.class);
            }
        } catch (JacksonException e) {
            log.warn("Could not read the order of a '{}' trade update: {}; raw: {}", eventName, e.getMessage(), raw);
        }
        TradeUpdate update = new TradeUpdate(
                event,
                eventName,
                order,
                instant(data.get("timestamp")),
                text(data.get("execution_id")),
                decimal(data.get("price")),
                decimal(data.get("qty")),
                decimal(data.get("position_qty")),
                raw);
        for (TradeUpdateListener listener : listeners) {
            try {
                listener.onTradeUpdate(update);
            } catch (RuntimeException e) {
                log.warn("Trade update listener {} failed: {}", listener, e.toString());
            }
        }
    }

    private static @Nullable String text(@Nullable JsonNode node) {
        return node == null || node.isNull() ? null : node.asString();
    }

    private static @Nullable Instant instant(@Nullable JsonNode node) {
        String value = text(node);
        return value == null || value.isEmpty() ? null : Instant.parse(value);
    }

    private static @Nullable BigDecimal decimal(@Nullable JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        return node.isNumber() ? node.decimalValue() : new BigDecimal(node.asString());
    }
}
