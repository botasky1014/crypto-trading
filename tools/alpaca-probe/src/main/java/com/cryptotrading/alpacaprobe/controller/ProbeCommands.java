package com.cryptotrading.alpacaprobe.controller;

import com.cryptotrading.alpaca.model.Symbol;
import com.cryptotrading.alpaca.model.marketdata.Orderbook;
import com.cryptotrading.alpaca.model.marketdata.Quote;
import com.cryptotrading.alpaca.model.stream.MinuteBar;
import com.cryptotrading.alpaca.model.stream.OrderbookUpdate;
import com.cryptotrading.alpaca.model.stream.QuoteTick;
import com.cryptotrading.alpaca.model.stream.TradeTick;
import com.cryptotrading.alpaca.model.trading.Activity;
import com.cryptotrading.alpaca.model.trading.Order;
import com.cryptotrading.alpaca.model.trading.OrderSide;
import com.cryptotrading.alpaca.model.trading.PlaceOrderRequest;
import com.cryptotrading.alpaca.model.trading.TimeInForce;
import com.cryptotrading.alpaca.stream.MarketDataListener;
import com.cryptotrading.alpacaprobe.service.ProbeService;
import com.cryptotrading.alpacaprobe.service.ProbeService.StreamResult;
import java.io.IOException;
import java.io.PrintWriter;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.shell.core.command.CommandContext;
import org.springframework.shell.core.command.annotation.Argument;
import org.springframework.shell.core.command.annotation.Arguments;
import org.springframework.shell.core.command.annotation.Command;
import org.springframework.shell.core.command.annotation.Option;
import org.springframework.stereotype.Component;

/** The probe's commands (P2-T08). Orders are only sent after the user types {@code yes}. */
@Component
public class ProbeCommands {

    static final String GROUP = "Alpaca";

    /** Longest stream / recording, so that a typo does not keep a connection to the paper account for days. */
    static final Duration MAX_STREAM = Duration.ofHours(2);

    private final ProbeService probe;
    private final Confirmation confirmation;

    public ProbeCommands(ProbeService probe, Confirmation confirmation) {
        this.probe = probe;
        this.confirmation = confirmation;
    }

    @Command(name = "target", group = GROUP, description = "Show where the probe is connected (paper or mock)")
    public String target() {
        return probe.targetDescription();
    }

    @Command(
            name = "rate-limit",
            group = GROUP,
            description = "Rate limit headers of one trading API and one market data API request (read-only)")
    public String rateLimit() throws IOException, InterruptedException {
        StringBuilder out = new StringBuilder();
        for (boolean marketData : new boolean[] {false, true}) {
            ProbeService.RateLimitInfo info = probe.rateLimit(marketData);
            out.append(info.request()).append(" -> HTTP ").append(info.status()).append('\n');
            if (info.headers().isEmpty()) {
                out.append("  (no rate limit headers)\n");
            }
            info.headers()
                    .forEach((name, values) -> out.append("  ")
                            .append(name)
                            .append(": ")
                            .append(String.join(", ", values))
                            .append('\n'));
        }
        return out.toString().stripTrailing();
    }

    @Command(name = "account", group = GROUP, description = "Account: cash, equity, buying power")
    public String account() {
        return Formats.account(probe.account());
    }

    @Command(
            name = "assets",
            group = GROUP,
            description = "Trading rules of pairs, e.g. assets BTC/USD ETH/USD (no symbol: every crypto pair)")
    public String assets(@Arguments(description = "Pairs such as BTC/USD") @Nullable List<String> symbols) {
        return Formats.assets(probe.assets(symbols(symbols == null ? List.of() : symbols)));
    }

    @Command(name = "quote", group = GROUP, description = "Latest best bid and ask, e.g. quote BTC/USD")
    public String quote(@Argument(index = 0, description = "Pair such as BTC/USD") String symbol) {
        Symbol pair = symbol(symbol);
        Quote quote = probe.quote(pair);
        if (quote == null) {
            return "No quote for " + pair;
        }
        return pair + " bid " + Formats.num(quote.bidPrice()) + " x " + Formats.num(quote.bidSize()) + " / ask "
                + Formats.num(quote.askPrice()) + " x " + Formats.num(quote.askSize()) + " at " + quote.time();
    }

    @Command(name = "book", group = GROUP, description = "Latest order book, e.g. book BTC/USD --depth 10")
    public String book(
            @Argument(index = 0, description = "Pair such as BTC/USD") String symbol,
            @Option(longName = "depth", description = "Levels per side", defaultValue = "5") int depth) {
        Symbol pair = symbol(symbol);
        Orderbook book = probe.orderbook(pair);
        return book == null ? "No order book for " + pair : Formats.orderbook(pair.value(), book, Math.max(1, depth));
    }

    @Command(
            name = "stream-market",
            group = GROUP,
            description = "Print the market data stream (trades, quotes, order books, bars) for some seconds, e.g."
                    + " stream-market BTC/USD,ETH/USD 30")
    public String streamMarket(
            @Argument(index = 0, description = "Comma-separated pairs") String symbols,
            @Argument(index = 1, description = "Seconds") String seconds,
            CommandContext context)
            throws InterruptedException {
        Set<Symbol> pairs = commaSeparated(symbols);
        Duration duration = duration(seconds, "seconds", Duration::ofSeconds);
        Counts counts = new Counts();
        PrintWriter out = context.outputWriter();
        StreamResult result = probe.streamMarketData(pairs, duration, printer(out, counts));
        return summary("market data", result, counts);
    }

    @Command(
            name = "stream-trades",
            group = GROUP,
            description = "Print the trade updates stream for some seconds, e.g. stream-trades 60")
    public String streamTrades(@Argument(index = 0, description = "Seconds") String seconds, CommandContext context)
            throws InterruptedException {
        Duration duration = duration(seconds, "seconds", Duration::ofSeconds);
        Counts counts = new Counts();
        PrintWriter out = context.outputWriter();
        StreamResult result = probe.streamTradeUpdates(duration, update -> {
            counts.add(update.eventName());
            print(out, Formats.tradeUpdate(update));
        });
        return summary("trade updates", result, counts);
    }

    @Command(
            name = "order-limit",
            group = GROUP,
            description = "Limit order after confirmation, e.g. order-limit BTC/USD buy 0.001 50000 gtc")
    public String orderLimit(
            @Argument(index = 0, description = "Pair such as BTC/USD") String symbol,
            @Argument(index = 1, description = "buy or sell") String side,
            @Argument(index = 2, description = "Quantity in the base asset") String qty,
            @Argument(index = 3, description = "Limit price") String price,
            @Argument(index = 4, description = "gtc or ioc", defaultValue = "gtc") String tif,
            CommandContext context) {
        PlaceOrderRequest request = PlaceOrderRequest.limit(
                symbol(symbol), side(side), decimal(qty, "qty"), decimal(price, "price"), tif(tif), newClientOrderId());
        return send(request, context);
    }

    @Command(
            name = "order-market",
            group = GROUP,
            description = "Market order after confirmation, by quantity or amount, e.g."
                    + " order-market BTC/USD buy --qty 0.001 / order-market BTC/USD buy --notional 25")
    public String orderMarket(
            @Argument(index = 0, description = "Pair such as BTC/USD") String symbol,
            @Argument(index = 1, description = "buy or sell") String side,
            @Option(longName = "qty", description = "Quantity in the base asset") @Nullable String qty,
            @Option(longName = "notional", description = "Amount in the quote currency (USD)") @Nullable
                    String notional,
            @Option(longName = "tif", description = "gtc or ioc", defaultValue = "gtc") String tif,
            CommandContext context) {
        if ((qty == null) == (notional == null)) {
            throw new IllegalArgumentException("Give exactly one of --qty and --notional");
        }
        PlaceOrderRequest request = qty != null
                ? PlaceOrderRequest.marketQty(
                        symbol(symbol), side(side), decimal(qty, "qty"), tif(tif), newClientOrderId())
                : PlaceOrderRequest.marketNotional(
                        symbol(symbol),
                        side(side),
                        decimal(String.valueOf(notional), "notional"),
                        tif(tif),
                        newClientOrderId());
        return send(request, context);
    }

    @Command(name = "order-get", group = GROUP, description = "An order by client order ID, e.g. order-get probe-...")
    public String orderGet(@Argument(index = 0, description = "client_order_id") String clientOrderId) {
        return Formats.order(probe.orderByClientOrderId(required(clientOrderId, "client order ID")));
    }

    @Command(name = "order-cancel", group = GROUP, description = "Cancel an order by its order ID (UUID)")
    public String orderCancel(@Argument(index = 0, description = "Order ID") String orderId) {
        UUID id;
        try {
            id = UUID.fromString(required(orderId, "order ID"));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("The order ID is a UUID (see orders-open), got '" + orderId + "'", e);
        }
        probe.cancelOrder(id);
        return "Cancel request accepted for " + id + " (the canceled event arrives on stream-trades)";
    }

    @Command(name = "orders-open", group = GROUP, description = "Open orders, newest first")
    public String ordersOpen() {
        List<Order> orders = probe.openOrders();
        if (orders.isEmpty()) {
            return "No open orders";
        }
        return String.join("\n", orders.stream().map(Formats::orderLine).toList());
    }

    @Command(name = "positions", group = GROUP, description = "Open positions")
    public String positions() {
        var positions = probe.positions();
        if (positions.isEmpty()) {
            return "No positions";
        }
        return String.join("\n", positions.stream().map(Formats::position).toList());
    }

    @Command(
            name = "activities",
            group = GROUP,
            description = "Account activities of one type, newest first, e.g. activities --type CFEE (crypto fees),"
                    + " --type FILL, --type FEE")
    public String activities(
            @Option(longName = "type", description = "Activity type: CFEE, FILL, FEE, ...", required = true)
                    String type,
            @Option(longName = "after", description = "Only after this time (RFC 3339)") @Nullable String after) {
        List<Activity> activities = probe.activities(type.toUpperCase(Locale.ROOT), instant(after));
        if (activities.isEmpty()) {
            return "No " + type.toUpperCase(Locale.ROOT) + " activities";
        }
        return String.join("\n", activities.stream().map(Formats::activity).toList());
    }

    @Command(
            name = "record",
            group = GROUP,
            description = "Record the market data stream for some minutes into a replay file (gzip JSON Lines), e.g."
                    + " record BTC/USD,ETH/USD 10 replay-default.jsonl.gz")
    public String record(
            @Argument(index = 0, description = "Comma-separated pairs") String symbols,
            @Argument(index = 1, description = "Minutes") String minutes,
            @Argument(index = 2, description = "Output file") String file,
            CommandContext context)
            throws IOException, InterruptedException {
        return recordFor(symbols, duration(minutes, "minutes", Duration::ofMinutes), file, context);
    }

    /** {@link #record} with any duration (tests record for seconds); not a shell command. */
    public String recordFor(String symbols, Duration duration, String file, CommandContext context)
            throws IOException, InterruptedException {
        Set<Symbol> pairs = commaSeparated(symbols);
        Path path = Path.of(required(file, "file")).toAbsolutePath();
        if (Files.exists(path)) {
            throw new IllegalArgumentException(path + " exists already; choose another file");
        }
        Path parent = path.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        PrintWriter out = context.outputWriter();
        print(out, "Recording " + pairs + " for " + duration.toSeconds() + " seconds to " + path);
        Counts counts = new Counts();
        StreamResult result = probe.record(pairs, duration, path, counter(counts));
        return summary("recording", result, counts) + "\nfile " + path + " (" + Files.size(path) + " bytes)";
    }

    // ---- orders ----

    private String send(PlaceOrderRequest request, CommandContext context) {
        String summary = "Target   " + probe.targetDescription()
                + (probe.isPaper() ? "  <-- REAL PAPER ACCOUNT" : "") + "\nOrder    "
                + Formats.lower(request.type()) + " " + Formats.lower(request.side()) + " "
                + (request.qty() != null
                        ? Formats.num(request.qty()) + " " + request.symbol()
                        : request.symbol() + " for " + Formats.num(request.notional()) + " USD")
                + (request.limitPrice() != null ? " @ " + Formats.num(request.limitPrice()) : "")
                + " " + Formats.lower(request.timeInForce())
                + "\nclient_order_id " + request.clientOrderId();
        if (!confirmation.confirm(context, summary)) {
            return "Not sent.";
        }
        Order order = probe.placeOrder(request);
        return "Sent.\n" + Formats.order(order);
    }

    static String newClientOrderId() {
        return "probe-" + UUID.randomUUID();
    }

    // ---- streams ----

    private static MarketDataListener printer(PrintWriter out, Counts counts) {
        return new MarketDataListener() {
            @Override
            public void onTrade(TradeTick trade) {
                counts.add("trade");
                print(out, Formats.trade(trade));
            }

            @Override
            public void onQuote(QuoteTick quote) {
                counts.add("quote");
                print(out, Formats.quote(quote));
            }

            @Override
            public void onOrderbook(OrderbookUpdate orderbook) {
                counts.add(orderbook.reset() ? "book snapshot" : "book update");
                print(out, Formats.book(orderbook));
            }

            @Override
            public void onBar(MinuteBar bar) {
                counts.add("bar");
                print(out, Formats.bar(bar));
            }

            @Override
            public void onConnected() {
                print(out, "connected");
            }
        };
    }

    /** While recording only the counts are kept: the file has the messages. */
    private static MarketDataListener counter(Counts counts) {
        return new MarketDataListener() {
            @Override
            public void onTrade(TradeTick trade) {
                counts.add("trade");
            }

            @Override
            public void onQuote(QuoteTick quote) {
                counts.add("quote");
            }

            @Override
            public void onOrderbook(OrderbookUpdate orderbook) {
                counts.add(orderbook.reset() ? "book snapshot" : "book update");
            }

            @Override
            public void onBar(MinuteBar bar) {
                counts.add("bar");
            }
        };
    }

    private static void print(PrintWriter out, String line) {
        synchronized (out) {
            out.println(line);
            out.flush();
        }
    }

    private static String summary(String what, StreamResult result, Counts counts) {
        return "---\n" + what + ": " + (result.connected() ? "connected" : "NOT connected") + ", " + result.detail()
                + (result.lastError() != null ? ", last error: " + result.lastError() : "")
                + "\nmessages: " + (counts.isEmpty() ? "none" : counts);
    }

    /** Message counts by kind, in first-seen order; listeners call it from the stream thread. */
    private static final class Counts {

        private final Map<String, Long> counts = new LinkedHashMap<>();

        synchronized void add(String kind) {
            counts.merge(kind, 1L, Long::sum);
        }

        synchronized boolean isEmpty() {
            return counts.isEmpty();
        }

        @Override
        public synchronized String toString() {
            return String.join(
                    ", ",
                    counts.entrySet().stream()
                            .map(e -> e.getKey() + " " + e.getValue())
                            .toList());
        }
    }

    // ---- parsing ----

    static Symbol symbol(@Nullable String value) {
        String text = required(value, "pair").trim().toUpperCase(Locale.ROOT);
        try {
            return text.contains("-") ? Symbol.fromPath(text) : Symbol.parse(text);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("A pair looks like BTC/USD, got '" + value + "'", e);
        }
    }

    static Set<Symbol> symbols(List<String> values) {
        Set<Symbol> result = new LinkedHashSet<>();
        values.forEach(v -> result.addAll(commaSeparated(v)));
        return result;
    }

    static Set<Symbol> commaSeparated(@Nullable String values) {
        Set<Symbol> result = new LinkedHashSet<>();
        Arrays.stream(required(values, "pairs").split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .forEach(s -> result.add(symbol(s)));
        if (result.isEmpty()) {
            throw new IllegalArgumentException("Give at least one pair, e.g. BTC/USD");
        }
        return result;
    }

    static OrderSide side(@Nullable String value) {
        return switch (required(value, "side").toLowerCase(Locale.ROOT)) {
            case "buy" -> OrderSide.BUY;
            case "sell" -> OrderSide.SELL;
            default -> throw new IllegalArgumentException("side is buy or sell, got '" + value + "'");
        };
    }

    static TimeInForce tif(@Nullable String value) {
        return switch (required(value, "time in force").toLowerCase(Locale.ROOT)) {
            case "gtc" -> TimeInForce.GTC;
            case "ioc" -> TimeInForce.IOC;
            default -> throw new IllegalArgumentException("time in force is gtc or ioc, got '" + value + "'");
        };
    }

    static BigDecimal decimal(@Nullable String value, String name) {
        try {
            BigDecimal decimal = new BigDecimal(required(value, name).trim());
            if (decimal.signum() <= 0) {
                throw new IllegalArgumentException(name + " must be > 0, got " + value);
            }
            return decimal;
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(name + " is not a number: '" + value + "'", e);
        }
    }

    static Duration duration(@Nullable String value, String unit, java.util.function.LongFunction<Duration> of) {
        long amount;
        try {
            amount = Long.parseLong(required(value, unit).trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(unit + " is a whole number, got '" + value + "'", e);
        }
        Duration duration = of.apply(amount);
        if (amount <= 0 || duration.compareTo(MAX_STREAM) > 0) {
            throw new IllegalArgumentException(unit + " must be > 0 and at most " + MAX_STREAM.toHours() + " hours");
        }
        return duration;
    }

    static @Nullable Instant instant(@Nullable String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return Instant.parse(value.trim());
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException("--after is an RFC 3339 time such as 2026-12-06T00:00:00Z", e);
        }
    }

    private static String required(@Nullable String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("Missing " + name);
        }
        return value;
    }
}
