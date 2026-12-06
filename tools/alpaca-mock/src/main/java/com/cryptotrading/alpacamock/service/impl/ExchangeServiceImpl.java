package com.cryptotrading.alpacamock.service.impl;

import com.cryptotrading.alpacamock.config.MockJson;
import com.cryptotrading.alpacamock.config.MockProperties;
import com.cryptotrading.alpacamock.config.MockProperties.AssetSettings;
import com.cryptotrading.alpacamock.model.Decimals;
import com.cryptotrading.alpacamock.model.dto.AccountDto;
import com.cryptotrading.alpacamock.model.dto.ActivityDto;
import com.cryptotrading.alpacamock.model.dto.AssetDto;
import com.cryptotrading.alpacamock.model.dto.BarDto;
import com.cryptotrading.alpacamock.model.dto.BarsResponse;
import com.cryptotrading.alpacamock.model.dto.OrderDto;
import com.cryptotrading.alpacamock.model.dto.OrderbookDto;
import com.cryptotrading.alpacamock.model.dto.PlaceOrderBody;
import com.cryptotrading.alpacamock.model.dto.PositionDto;
import com.cryptotrading.alpacamock.model.dto.QuoteDto;
import com.cryptotrading.alpacamock.model.dto.SetOrderbookRequest;
import com.cryptotrading.alpacamock.model.dto.TradeUpdateDto;
import com.cryptotrading.alpacamock.model.enums.OrderSide;
import com.cryptotrading.alpacamock.model.enums.OrderStatus;
import com.cryptotrading.alpacamock.model.enums.OrderType;
import com.cryptotrading.alpacamock.model.enums.TimeInForce;
import com.cryptotrading.alpacamock.model.enums.TradeEvent;
import com.cryptotrading.alpacamock.service.ExchangeService;
import com.cryptotrading.alpacamock.service.MockApiException;
import com.cryptotrading.alpacamock.service.TradeUpdateStreamService;
import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * In-memory exchange. One lock guards everything, so an order, its fills and the account always change
 * together; trade updates are queued inside the lock and therefore leave in the order they happened.
 *
 * <p>Matching (design.md 5.8): an incoming order is a taker and trades at the prices of the opposite levels
 * (best first, partial fills across levels); what is left of a limit order rests and later fills at its own
 * limit price (maker) when an order book update crosses it. A market order with time in force gtc keeps
 * taking liquidity as it appears; ioc cancels the rest. Fills remove the liquidity from the mock's copy of
 * the book until the market data updates that level again.
 */
@Service
public class ExchangeServiceImpl implements ExchangeService {

    private static final Logger log = LoggerFactory.getLogger(ExchangeServiceImpl.class);

    private static final BigDecimal BPS = new BigDecimal("10000");
    private static final BigDecimal MIN_BUY_COST = BigDecimal.TEN;
    private static final int MAX_CLIENT_ORDER_ID_LENGTH = 128;
    private static final int MAX_BARS_PER_SYMBOL = 20_000;
    private static final int DEFAULT_BARS_LIMIT = 1000;
    private static final int MAX_BARS_LIMIT = 10_000;
    private static final DateTimeFormatter ACTIVITY_ID_TIME =
            DateTimeFormatter.ofPattern("yyyyMMddHHmmssSSS").withZone(ZoneOffset.UTC);

    private final MockProperties properties;
    private final TradeUpdateStreamService tradeUpdates;
    private final Clock clock;
    /** By normalized symbol ({@code BTCUSD}) and by asset ID. */
    private final Map<String, AssetSettings> assets = new LinkedHashMap<>();

    private final Map<String, OrderBook> books = new HashMap<>();
    private final Map<String, QuoteDto> quotes = new HashMap<>();
    private final Map<String, NavigableMap<Instant, BarDto>> bars = new HashMap<>();

    private BigDecimal cash = BigDecimal.ZERO;
    private BigDecimal lastEquity = BigDecimal.ZERO;
    private final Map<String, Holding> holdings = new LinkedHashMap<>();
    private final Map<UUID, MockOrder> orders = new LinkedHashMap<>();
    private final Map<String, MockOrder> ordersByClientId = new HashMap<>();
    private final List<ActivityRecord> activities = new ArrayList<>();
    private long sequence;
    private final Instant accountCreatedAt;

    @Autowired
    public ExchangeServiceImpl(MockProperties properties, TradeUpdateStreamService tradeUpdates) {
        this(properties, tradeUpdates, Clock.systemUTC());
    }

    ExchangeServiceImpl(MockProperties properties, TradeUpdateStreamService tradeUpdates, Clock clock) {
        this.properties = properties;
        this.tradeUpdates = tradeUpdates;
        this.clock = clock;
        for (AssetSettings asset : properties.getAssets()) {
            assets.put(normalize(asset.getSymbol()), asset);
            assets.put(asset.getId(), asset);
        }
        this.accountCreatedAt = clock.instant();
        reset();
    }

    // ---- Trading API ----

    @Override
    public synchronized AccountDto account() {
        BigDecimal reserved = BigDecimal.ZERO;
        for (MockOrder order : orders.values()) {
            if (order.isOpen()) {
                reserved = reserved.add(order.reservedCash);
            }
        }
        BigDecimal positionsValue = BigDecimal.ZERO;
        for (Map.Entry<String, Holding> entry : holdings.entrySet()) {
            positionsValue =
                    positionsValue.add(entry.getValue().qty.multiply(markPrice(entry.getKey(), entry.getValue())));
        }
        String buyingPower = Decimals.str(cash.subtract(reserved));
        String equity = Decimals.str(cash.add(positionsValue));
        MockProperties.Account account = properties.getAccount();
        return new AccountDto(
                account.getId(),
                account.getAccountNumber(),
                "ACTIVE",
                "ACTIVE",
                1,
                "USD",
                Decimals.str(cash),
                buyingPower,
                buyingPower,
                buyingPower,
                buyingPower,
                equity,
                equity,
                Decimals.str(lastEquity),
                Decimals.str(positionsValue),
                "0",
                Decimals.str(positionsValue),
                "0",
                "0",
                "0",
                "0",
                "1",
                "0",
                "0",
                false,
                false,
                false,
                false,
                false,
                false,
                accountCreatedAt,
                LocalDate.ofInstant(clock.instant(), ZoneOffset.UTC));
    }

    @Override
    public synchronized List<AssetDto> assets(@Nullable String status) {
        if (status != null && !status.equals("active")) {
            return List.of();
        }
        return properties.getAssets().stream().map(ExchangeServiceImpl::toDto).toList();
    }

    @Override
    public synchronized AssetDto asset(String symbolOrId) {
        AssetSettings asset = findAsset(symbolOrId);
        if (asset == null) {
            throw MockApiException.notFound("asset not found for " + symbolOrId);
        }
        return toDto(asset);
    }

    @Override
    public synchronized OrderDto placeOrder(PlaceOrderBody body) {
        AssetSettings asset = requireAsset(body.symbol());
        String symbol = asset.getSymbol();
        OrderSide side = parse(body.side(), "side", OrderSide::parse);
        OrderType type = parse(body.type(), "type", OrderType::parse);
        TimeInForce timeInForce = parse(body.timeInForce(), "time_in_force", TimeInForce::parse);
        BigDecimal qty = body.qty();
        BigDecimal notional = body.notional();
        BigDecimal limitPrice = body.limitPrice();
        validate(asset, type, qty, notional, limitPrice, body.stopPrice());
        String clientOrderId = clientOrderId(body.clientOrderId());
        rejectWashTrade(symbol, side, limitPrice);

        Instant now = clock.instant();
        MockOrder order = new MockOrder(
                UUID.randomUUID(),
                clientOrderId,
                symbol,
                asset.getId(),
                side,
                type,
                timeInForce,
                qty,
                notional,
                limitPrice,
                now,
                ++sequence);
        reserve(order, asset);
        orders.put(order.id, order);
        ordersByClientId.put(clientOrderId, order);
        OrderDto accepted = order.toAcceptedDto();

        // The paper account sends pending_new, then new (P2-T09).
        publish(TradeEvent.PENDING_NEW, order, now, null, null, null);
        order.status = OrderStatus.NEW;
        publish(TradeEvent.NEW, order, now, null, null, null);
        match(order, true);
        if (order.isOpen() && timeInForce == TimeInForce.IOC) {
            cancel(order);
        }
        log.info(
                "Order {} {} {} {} {} -> {}",
                order.id,
                side.value(),
                type.value(),
                symbol,
                qty != null ? qty.toPlainString() : "notional " + notional,
                order.status.value());
        return accepted;
    }

    @Override
    public synchronized OrderDto order(UUID id) {
        return requireOrder(id).toDto();
    }

    @Override
    public synchronized OrderDto orderByClientOrderId(String clientOrderId) {
        MockOrder order = ordersByClientId.get(clientOrderId);
        if (order == null) {
            throw MockApiException.notFound("order not found for " + clientOrderId);
        }
        return order.toDto();
    }

    @Override
    public synchronized void cancelOrder(UUID id) {
        MockOrder order = requireOrder(id);
        if (!order.isOpen()) {
            throw MockApiException.unprocessable("order is already in \"" + order.status.value() + "\" state");
        }
        cancel(order);
    }

    @Override
    public synchronized List<OrderDto> orders(
            String status, int limit, boolean ascending, @Nullable Set<String> symbols) {
        Set<String> wanted = null;
        if (symbols != null) {
            wanted = new HashSet<>();
            for (String symbol : symbols) {
                AssetSettings asset = findAsset(symbol);
                wanted.add(asset == null ? symbol : asset.getSymbol());
            }
        }
        Comparator<MockOrder> order = Comparator.comparingLong(o -> o.sequence);
        List<MockOrder> selected = new ArrayList<>();
        for (MockOrder candidate : orders.values()) {
            boolean statusMatches = switch (status) {
                case "open" -> candidate.isOpen();
                case "closed" -> !candidate.isOpen();
                case "all" -> true;
                default -> throw MockApiException.unprocessable("invalid status " + status);
            };
            if (statusMatches && (wanted == null || wanted.contains(candidate.symbol))) {
                selected.add(candidate);
            }
        }
        selected.sort(ascending ? order : order.reversed());
        return selected.stream()
                .limit(Math.max(1, Math.min(limit, 500)))
                .map(MockOrder::toDto)
                .toList();
    }

    @Override
    public synchronized List<PositionDto> positions() {
        List<PositionDto> result = new ArrayList<>();
        holdings.forEach((symbol, holding) -> {
            AssetSettings asset = assets.get(normalize(symbol));
            BigDecimal price = markPrice(symbol, holding);
            BigDecimal marketValue = holding.qty.multiply(price);
            BigDecimal costBasis = holding.qty.multiply(holding.avgEntryPrice);
            BigDecimal pl = marketValue.subtract(costBasis);
            BigDecimal plpc = costBasis.signum() == 0 ? BigDecimal.ZERO : pl.divide(costBasis, MathContext.DECIMAL64);
            result.add(new PositionDto(
                    asset == null ? "" : asset.getId(),
                    normalize(symbol),
                    "CRYPTO",
                    "crypto",
                    false,
                    Decimals.str(holding.qty),
                    Decimals.str(holding.qty.subtract(reservedQty(symbol))),
                    Decimals.str(holding.avgEntryPrice),
                    "long",
                    Decimals.str(marketValue),
                    Decimals.str(costBasis),
                    Decimals.str(pl),
                    Decimals.str(plpc.round(new MathContext(10))),
                    Decimals.str(price)));
        });
        return result;
    }

    @Override
    public synchronized List<ActivityDto> activities(
            @Nullable Set<String> types,
            @Nullable Instant after,
            @Nullable Instant until,
            boolean ascending,
            int pageSize,
            @Nullable String pageToken) {
        List<ActivityRecord> selected = new ArrayList<>();
        for (ActivityRecord record : activities) {
            if ((types == null || types.contains(record.dto.activityType()))
                    && (after == null || record.time.isAfter(after))
                    && (until == null || !record.time.isAfter(until))) {
                selected.add(record);
            }
        }
        Comparator<ActivityRecord> bySequence = Comparator.comparingLong(r -> r.sequence);
        selected.sort(ascending ? bySequence : bySequence.reversed());
        int from = 0;
        if (pageToken != null && !pageToken.isEmpty()) {
            for (int i = 0; i < selected.size(); i++) {
                if (selected.get(i).dto.id().equals(pageToken)) {
                    from = i + 1;
                    break;
                }
            }
        }
        int size = Math.max(1, Math.min(pageSize, 100));
        return selected.subList(from, Math.min(selected.size(), from + size)).stream()
                .map(r -> r.dto)
                .toList();
    }

    // ---- Market data ----

    @Override
    public synchronized void onMarketData(List<ObjectNode> messages) {
        Set<String> changed = new HashSet<>();
        for (ObjectNode message : messages) {
            String symbol = message.path("S").asString("");
            if (symbol.isEmpty()) {
                continue;
            }
            switch (message.path("T").asString("")) {
                case "o" -> {
                    books.computeIfAbsent(symbol, s -> new OrderBook()).apply(message);
                    changed.add(symbol);
                }
                case "q" -> quotes.put(symbol, toQuote(message));
                case "b" -> addBar(symbol, toBar(message));
                default -> {
                    // trades are only forwarded to subscribers
                }
            }
        }
        changed.forEach(this::matchOpenOrders);
    }

    @Override
    public synchronized List<ObjectNode> setOrderbook(SetOrderbookRequest request) {
        AssetSettings asset = requireAsset(request.symbol());
        String symbol = asset.getSymbol();
        Instant now = clock.instant();
        OrderBook book = books.computeIfAbsent(symbol, s -> new OrderBook());
        book.replace(
                request.bids() == null ? List.of() : request.bids(),
                request.asks() == null ? List.of() : request.asks(),
                now);
        List<ObjectNode> messages = new ArrayList<>();
        messages.add(book.toSnapshotMessage(symbol));
        Map.Entry<BigDecimal, BigDecimal> bid = book.bestBid();
        Map.Entry<BigDecimal, BigDecimal> ask = book.bestAsk();
        if (bid != null && ask != null) {
            QuoteDto quote = new QuoteDto(bid.getKey(), bid.getValue(), ask.getKey(), ask.getValue(), now);
            quotes.put(symbol, quote);
            ObjectNode message = MockJson.MAPPER.createObjectNode();
            message.put("T", "q");
            message.put("S", symbol);
            message.put("bp", quote.bp());
            message.put("bs", quote.bs());
            message.put("ap", quote.ap());
            message.put("as", quote.askSize());
            message.put("t", now.toString());
            messages.add(message);
        }
        matchOpenOrders(symbol);
        return messages;
    }

    @Override
    public synchronized @Nullable ObjectNode orderbookSnapshot(String symbol) {
        OrderBook book = books.get(symbol);
        return book == null ? null : book.toSnapshotMessage(symbol);
    }

    @Override
    public synchronized Set<String> orderbookSymbols() {
        return Set.copyOf(books.keySet());
    }

    @Override
    public synchronized Map<String, OrderbookDto> latestOrderbooks(Collection<String> symbols) {
        Map<String, OrderbookDto> result = new LinkedHashMap<>();
        for (String symbol : symbols) {
            OrderBook book = books.get(symbol);
            if (book != null) {
                result.put(symbol, book.toDto());
            }
        }
        return result;
    }

    @Override
    public synchronized Map<String, QuoteDto> latestQuotes(Collection<String> symbols) {
        Map<String, QuoteDto> result = new LinkedHashMap<>();
        for (String symbol : symbols) {
            QuoteDto quote = quotes.get(symbol);
            if (quote == null) {
                quote = quoteFromBook(books.get(symbol));
            }
            if (quote != null) {
                result.put(symbol, quote);
            }
        }
        return result;
    }

    @Override
    public synchronized BarsResponse bars(
            Collection<String> symbols,
            String timeframe,
            @Nullable Instant start,
            @Nullable Instant end,
            int limit,
            boolean ascending,
            @Nullable String pageToken) {
        if (!timeframe.equals("1Min") && !timeframe.equals("1T")) {
            throw MockApiException.badRequest(
                    "invalid timeframe " + timeframe + " (alpaca-mock only has 1Min bars from the replay)");
        }
        int pageLimit = limit <= 0 ? DEFAULT_BARS_LIMIT : Math.min(limit, MAX_BARS_LIMIT);
        List<Map.Entry<String, BarDto>> all = new ArrayList<>();
        for (String symbol : symbols.stream().sorted().toList()) {
            NavigableMap<Instant, BarDto> series = bars.get(symbol);
            if (series == null) {
                continue;
            }
            NavigableMap<Instant, BarDto> range = series;
            if (start != null) {
                range = range.tailMap(start, true);
            }
            if (end != null) {
                range = range.headMap(end, true);
            }
            Collection<BarDto> ordered =
                    ascending ? range.values() : range.descendingMap().values();
            ordered.forEach(bar -> all.add(Map.entry(symbol, bar)));
        }
        int offset = decodePageToken(pageToken);
        int to = Math.min(all.size(), offset + pageLimit);
        Map<String, List<BarDto>> page = new LinkedHashMap<>();
        for (Map.Entry<String, BarDto> entry : all.subList(Math.min(offset, to), to)) {
            page.computeIfAbsent(entry.getKey(), s -> new ArrayList<>()).add(entry.getValue());
        }
        String next = to < all.size()
                ? Base64.getEncoder().encodeToString(Integer.toString(to).getBytes(StandardCharsets.UTF_8))
                : null;
        return new BarsResponse(page, next);
    }

    @Override
    public synchronized void reset() {
        MockProperties.Account account = properties.getAccount();
        cash = account.getInitialCash();
        holdings.clear();
        BigDecimal equity = cash;
        for (MockProperties.PositionSettings position : account.getInitialPositions()) {
            AssetSettings asset = requireAsset(position.getSymbol());
            holdings.put(asset.getSymbol(), new Holding(position.getQty(), position.getAvgEntryPrice()));
            equity = equity.add(position.getQty().multiply(position.getAvgEntryPrice()));
        }
        lastEquity = equity;
        orders.clear();
        ordersByClientId.clear();
        activities.clear();
        books.clear();
        quotes.clear();
        bars.clear();
    }

    // ---- Matching ----

    private void matchOpenOrders(String symbol) {
        List<MockOrder> open = orders.values().stream()
                .filter(o -> o.isOpen() && o.symbol.equals(symbol))
                .sorted(Comparator.comparingLong(o -> o.sequence))
                .toList();
        for (MockOrder order : open) {
            match(order, order.type == OrderType.MARKET);
        }
    }

    /**
     * Fills the order against the opposite side of its book. A taker trades at the level prices, a resting
     * limit order (maker) at its own limit price.
     */
    private void match(MockOrder order, boolean taker) {
        OrderBook book = books.get(order.symbol);
        AssetSettings asset = assets.get(normalize(order.symbol));
        if (book == null || asset == null) {
            return;
        }
        BigDecimal increment = asset.getMinTradeIncrement();
        NavigableMap<BigDecimal, BigDecimal> levels = book.opposite(order.side);
        while (order.isOpen()) {
            Map.Entry<BigDecimal, BigDecimal> level = levels.firstEntry();
            if (level == null || !crosses(order, level.getKey())) {
                return;
            }
            BigDecimal limit = order.limitPrice;
            BigDecimal price = taker || limit == null ? level.getKey() : limit;
            BigDecimal wanted;
            BigDecimal remainingQty = order.remainingQty();
            BigDecimal remainingNotional = order.remainingNotional();
            if (remainingQty != null) {
                wanted = remainingQty;
            } else if (remainingNotional != null) {
                wanted = floor(remainingNotional.divide(price, MathContext.DECIMAL64), increment);
            } else {
                return;
            }
            BigDecimal qty = floor(wanted.min(level.getValue()), increment);
            boolean limitedByCash = false;
            if (order.side == OrderSide.BUY) {
                BigDecimal affordable =
                        floor(availableCash().add(order.reservedCash).divide(price, MathContext.DECIMAL64), increment);
                if (affordable.compareTo(qty) < 0) {
                    qty = affordable;
                    limitedByCash = true;
                }
            }
            if (qty.signum() <= 0) {
                if (remainingNotional != null && order.filledQty.signum() > 0) {
                    complete(order);
                }
                return;
            }
            book.consume(order.side, level.getKey(), qty);
            fill(order, qty, price, taker, asset);
            if (limitedByCash) {
                return;
            }
        }
    }

    private static boolean crosses(MockOrder order, BigDecimal levelPrice) {
        BigDecimal limit = order.limitPrice;
        if (limit == null) {
            return true;
        }
        return order.side == OrderSide.BUY ? levelPrice.compareTo(limit) <= 0 : levelPrice.compareTo(limit) >= 0;
    }

    private void fill(MockOrder order, BigDecimal qty, BigDecimal price, boolean taker, AssetSettings asset) {
        Instant now = clock.instant();
        BigDecimal value = qty.multiply(price);
        BigDecimal feeRate = (taker
                        ? properties.getFees().getTakerBps()
                        : properties.getFees().getMakerBps())
                .divide(BPS, MathContext.DECIMAL64);
        BigDecimal fee;
        Holding holding = holdings.get(order.symbol);
        if (order.side == OrderSide.BUY) {
            // Crypto fees are charged in the asset received (Alpaca "Crypto Trading" docs).
            fee = qty.multiply(feeRate);
            cash = cash.subtract(value);
            BigDecimal limit = order.limitPrice;
            BigDecimal released = limit != null ? qty.multiply(limit) : value;
            order.reservedCash = order.reservedCash.subtract(released).max(BigDecimal.ZERO);
            BigDecimal received = qty.subtract(fee);
            if (holding == null) {
                holdings.put(order.symbol, new Holding(received, value.divide(received, MathContext.DECIMAL64)));
            } else {
                BigDecimal newQty = holding.qty.add(received);
                holding.avgEntryPrice =
                        holding.qty.multiply(holding.avgEntryPrice).add(value).divide(newQty, MathContext.DECIMAL64);
                holding.qty = newQty;
            }
        } else {
            fee = value.multiply(feeRate);
            cash = cash.add(value.subtract(fee));
            order.reservedQty = order.reservedQty.subtract(qty).max(BigDecimal.ZERO);
            if (holding != null) {
                holding.qty = holding.qty.subtract(qty);
                if (holding.qty.signum() <= 0) {
                    holdings.remove(order.symbol);
                }
            }
        }
        order.filledQty = order.filledQty.add(qty);
        order.filledValue = order.filledValue.add(value);
        order.updatedAt = now;
        boolean done = isDone(order, asset, price);
        if (done) {
            order.status = OrderStatus.FILLED;
            order.filledAt = now;
            release(order);
        } else {
            order.status = OrderStatus.PARTIALLY_FILLED;
        }
        addFillActivity(order, qty, price, now, done);
        if (fee.signum() > 0) {
            addFeeActivity(order, fee, price, now);
        }
        Holding after = holdings.get(order.symbol);
        publish(
                done ? TradeEvent.FILL : TradeEvent.PARTIAL_FILL,
                order,
                now,
                price,
                qty,
                after == null ? BigDecimal.ZERO : after.qty);
    }

    private static boolean isDone(MockOrder order, AssetSettings asset, BigDecimal lastPrice) {
        BigDecimal remainingQty = order.remainingQty();
        if (remainingQty != null) {
            return remainingQty.signum() <= 0;
        }
        BigDecimal remainingNotional = order.remainingNotional();
        return remainingNotional == null
                || floor(remainingNotional.divide(lastPrice, MathContext.DECIMAL64), asset.getMinTradeIncrement())
                                .signum()
                        <= 0;
    }

    private void complete(MockOrder order) {
        Instant now = clock.instant();
        order.status = OrderStatus.FILLED;
        order.filledAt = now;
        order.updatedAt = now;
        release(order);
        publish(TradeEvent.FILL, order, now, null, null, null);
    }

    private void cancel(MockOrder order) {
        Instant now = clock.instant();
        order.status = OrderStatus.CANCELED;
        order.canceledAt = now;
        order.updatedAt = now;
        release(order);
        publish(TradeEvent.CANCELED, order, now, null, null, null);
    }

    private static void release(MockOrder order) {
        order.reservedCash = BigDecimal.ZERO;
        order.reservedQty = BigDecimal.ZERO;
    }

    private void publish(
            TradeEvent event,
            MockOrder order,
            Instant at,
            @Nullable BigDecimal price,
            @Nullable BigDecimal qty,
            @Nullable BigDecimal positionQty) {
        tradeUpdates.publish(new TradeUpdateDto(
                event,
                price == null ? null : UUID.randomUUID().toString(),
                order.toDto(),
                at,
                Decimals.strOrNull(price),
                Decimals.strOrNull(qty),
                Decimals.strOrNull(positionQty)));
    }

    // ---- Validation and reservation ----

    private void validate(
            AssetSettings asset,
            OrderType type,
            @Nullable BigDecimal qty,
            @Nullable BigDecimal notional,
            @Nullable BigDecimal limitPrice,
            @Nullable BigDecimal stopPrice) {
        if (stopPrice != null) {
            throw MockApiException.unprocessable("stop_price is not supported for crypto market and limit orders");
        }
        if ((qty == null) == (notional == null)) {
            throw MockApiException.unprocessable("qty or notional is required, but not both");
        }
        if (type == OrderType.LIMIT && limitPrice == null) {
            throw MockApiException.unprocessable("limit_price is required for limit orders");
        }
        if (type == OrderType.LIMIT && notional != null) {
            throw MockApiException.unprocessable("notional is only supported for market orders");
        }
        if (type == OrderType.MARKET && limitPrice != null) {
            throw MockApiException.unprocessable("limit_price must not be set for market orders");
        }
        if (qty != null) {
            if (qty.signum() <= 0) {
                throw MockApiException.unprocessable("qty must be > 0");
            }
            if (qty.compareTo(asset.getMinOrderSize()) < 0) {
                throw MockApiException.unprocessable("qty must be >= " + Decimals.str(asset.getMinOrderSize()));
            }
            if (!isMultiple(qty, asset.getMinTradeIncrement())) {
                throw MockApiException.unprocessable(
                        "qty must be a multiple of " + Decimals.str(asset.getMinTradeIncrement()));
            }
        }
        if (notional != null && notional.signum() <= 0) {
            throw MockApiException.unprocessable("notional must be > 0");
        }
        if (limitPrice != null) {
            if (limitPrice.signum() <= 0) {
                throw MockApiException.unprocessable("limit_price must be > 0");
            }
            if (!isMultiple(limitPrice, asset.getPriceIncrement())) {
                throw MockApiException.unprocessable("invalid limit_price " + limitPrice.toPlainString()
                        + ". sub-penny increment does not fulfill minimum pricing criteria");
            }
        }
    }

    /**
     * Alpaca's wash trade protection (P2-T09): a limit order that would trade against an open order of the same
     * account on the other side is rejected. Market orders were accepted while an own sell limit was open.
     */
    private void rejectWashTrade(String symbol, OrderSide side, @Nullable BigDecimal limitPrice) {
        if (limitPrice == null) {
            return;
        }
        for (MockOrder open : orders.values()) {
            BigDecimal openLimit = open.limitPrice;
            if (!open.isOpen() || !open.symbol.equals(symbol) || open.side == side || openLimit == null) {
                continue;
            }
            boolean crosses =
                    side == OrderSide.BUY ? limitPrice.compareTo(openLimit) >= 0 : limitPrice.compareTo(openLimit) <= 0;
            if (crosses) {
                throw MockApiException.forbidden("potential wash trade detected. use complex orders");
            }
        }
    }

    private String clientOrderId(@Nullable String requested) {
        if (requested == null) {
            return UUID.randomUUID().toString();
        }
        if (requested.isBlank() || requested.length() > MAX_CLIENT_ORDER_ID_LENGTH) {
            throw MockApiException.unprocessable(
                    "client_order_id must be 1 to " + MAX_CLIENT_ORDER_ID_LENGTH + " characters");
        }
        if (ordersByClientId.containsKey(requested)) {
            throw MockApiException.unprocessable("client_order_id must be unique");
        }
        return requested;
    }

    /** Blocks the cash (buy) or the asset (sell) the order may use; 403 when there is not enough. */
    private void reserve(MockOrder order, AssetSettings asset) {
        OrderBook book = books.get(order.symbol);
        BigDecimal qty = order.qty;
        BigDecimal notional = order.notional;
        if (order.side == OrderSide.BUY) {
            BigDecimal needed;
            BigDecimal limit = order.limitPrice;
            if (limit != null && qty != null) {
                needed = qty.multiply(limit);
            } else if (notional != null) {
                needed = notional;
            } else if (qty != null) {
                needed = estimateCost(book, qty, order.symbol);
            } else {
                throw new IllegalStateException("order without qty and notional");
            }
            // The paper account rejects buys below 10 USD (P2-T09); a 9.48 USD sell was accepted.
            if (needed.compareTo(MIN_BUY_COST) < 0) {
                throw MockApiException.forbidden("cost basis must be >= minimal amount of order 10");
            }
            BigDecimal available = availableCash();
            if (needed.compareTo(available) > 0) {
                throw MockApiException.forbidden("insufficient balance for USD (requested: " + Decimals.str(needed)
                        + ", available: " + Decimals.str(available) + ")");
            }
            order.reservedCash = needed;
        } else {
            BigDecimal needed;
            if (qty != null) {
                needed = qty;
            } else if (notional != null) {
                Map.Entry<BigDecimal, BigDecimal> bid = book == null ? null : book.bestBid();
                if (bid == null) {
                    throw MockApiException.unprocessable("no market data for " + order.symbol);
                }
                needed = notional.divide(bid.getKey(), 9, RoundingMode.UP);
            } else {
                throw new IllegalStateException("order without qty and notional");
            }
            Holding holding = holdings.get(order.symbol);
            BigDecimal available = holding == null ? BigDecimal.ZERO : holding.qty.subtract(reservedQty(order.symbol));
            if (needed.compareTo(available) > 0) {
                String base = asset.getSymbol().substring(0, asset.getSymbol().indexOf('/'));
                throw MockApiException.forbidden("insufficient balance for " + base + " (requested: "
                        + Decimals.str(needed) + ", available: " + Decimals.str(available) + ")");
            }
            order.reservedQty = needed;
        }
    }

    /** Cost of buying qty now, walking the asks; the rest beyond the book is priced at the last level. */
    private static BigDecimal estimateCost(@Nullable OrderBook book, BigDecimal qty, String symbol) {
        NavigableMap<BigDecimal, BigDecimal> asks = book == null ? null : book.opposite(OrderSide.BUY);
        if (asks == null || asks.isEmpty()) {
            throw MockApiException.unprocessable("no market data for " + symbol);
        }
        BigDecimal left = qty;
        BigDecimal cost = BigDecimal.ZERO;
        BigDecimal lastPrice = asks.firstKey();
        for (Map.Entry<BigDecimal, BigDecimal> level : asks.entrySet()) {
            BigDecimal take = left.min(level.getValue());
            cost = cost.add(take.multiply(level.getKey()));
            left = left.subtract(take);
            lastPrice = level.getKey();
            if (left.signum() <= 0) {
                break;
            }
        }
        return cost.add(left.multiply(lastPrice));
    }

    private BigDecimal availableCash() {
        BigDecimal reserved = BigDecimal.ZERO;
        for (MockOrder order : orders.values()) {
            if (order.isOpen()) {
                reserved = reserved.add(order.reservedCash);
            }
        }
        return cash.subtract(reserved);
    }

    private BigDecimal reservedQty(String symbol) {
        BigDecimal reserved = BigDecimal.ZERO;
        for (MockOrder order : orders.values()) {
            if (order.isOpen() && order.symbol.equals(symbol)) {
                reserved = reserved.add(order.reservedQty);
            }
        }
        return reserved;
    }

    // ---- Helpers ----

    private BigDecimal markPrice(String symbol, Holding holding) {
        OrderBook book = books.get(symbol);
        BigDecimal mid = book == null ? null : book.mid();
        if (mid != null) {
            return mid;
        }
        QuoteDto quote = quotes.get(symbol);
        if (quote != null) {
            return quote.bp().add(quote.ap()).divide(BigDecimal.TWO);
        }
        return holding.avgEntryPrice;
    }

    private void addFillActivity(MockOrder order, BigDecimal qty, BigDecimal price, Instant at, boolean done) {
        BigDecimal leaves = order.remainingQty();
        ActivityDto dto = new ActivityDto(
                activityId(at),
                "FILL",
                at,
                null,
                done ? "fill" : "partial_fill",
                // FILL activities name the pair with the slash (P2-T09); CFEE ones without (documented example).
                order.symbol,
                order.side.value(),
                Decimals.str(qty),
                Decimals.str(price),
                Decimals.str(order.filledQty),
                Decimals.str(leaves == null ? BigDecimal.ZERO : leaves),
                order.id.toString(),
                order.status.value(),
                null,
                null,
                null);
        activities.add(new ActivityRecord(at, ++sequence, dto));
    }

    /**
     * Alpaca posts CFEE activities at the end of the day; the mock posts one per fill right away. A buy pays
     * in the asset (negative {@code qty}), a sell in USD (negative {@code net_amount}).
     */
    private void addFeeActivity(MockOrder order, BigDecimal fee, BigDecimal price, Instant at) {
        boolean buy = order.side == OrderSide.BUY;
        ActivityDto dto = new ActivityDto(
                activityId(at),
                "CFEE",
                null,
                LocalDate.ofInstant(at, ZoneOffset.UTC),
                null,
                normalize(order.symbol),
                null,
                buy ? Decimals.str(fee.negate()) : null,
                Decimals.str(price),
                null,
                null,
                null,
                null,
                buy ? "0" : Decimals.str(fee.negate()),
                buy ? "Coin Pair Transaction Fee (Non USD)" : "Coin Pair Transaction Fee (USD)",
                "executed");
        activities.add(new ActivityRecord(at, ++sequence, dto));
    }

    private static String activityId(Instant at) {
        return ACTIVITY_ID_TIME.format(at) + "::" + UUID.randomUUID();
    }

    private void addBar(String symbol, BarDto bar) {
        NavigableMap<Instant, BarDto> series = bars.computeIfAbsent(symbol, s -> new TreeMap<>());
        series.put(bar.t(), bar);
        while (series.size() > MAX_BARS_PER_SYMBOL) {
            series.pollFirstEntry();
        }
    }

    private static QuoteDto toQuote(JsonNode message) {
        return new QuoteDto(
                message.path("bp").decimalValue(),
                message.path("bs").decimalValue(),
                message.path("ap").decimalValue(),
                message.path("as").decimalValue(),
                OrderBook.parseTime(message.path("t").asString(""), Instant.EPOCH));
    }

    private static BarDto toBar(JsonNode message) {
        return new BarDto(
                OrderBook.parseTime(message.path("t").asString(""), Instant.EPOCH),
                message.path("o").decimalValue(),
                message.path("h").decimalValue(),
                message.path("l").decimalValue(),
                message.path("c").decimalValue(),
                message.path("v").decimalValue(),
                message.path("n").asLong(0),
                message.path("vw").decimalValue());
    }

    private static @Nullable QuoteDto quoteFromBook(@Nullable OrderBook book) {
        if (book == null) {
            return null;
        }
        Map.Entry<BigDecimal, BigDecimal> bid = book.bestBid();
        Map.Entry<BigDecimal, BigDecimal> ask = book.bestAsk();
        if (bid == null || ask == null) {
            return null;
        }
        return new QuoteDto(bid.getKey(), bid.getValue(), ask.getKey(), ask.getValue(), book.time());
    }

    private static int decodePageToken(@Nullable String token) {
        if (token == null || token.isEmpty()) {
            return 0;
        }
        try {
            return Integer.parseInt(new String(Base64.getDecoder().decode(token), StandardCharsets.UTF_8));
        } catch (IllegalArgumentException e) {
            throw MockApiException.badRequest("invalid page_token");
        }
    }

    private MockOrder requireOrder(UUID id) {
        MockOrder order = orders.get(id);
        if (order == null) {
            throw MockApiException.notFound("order not found for " + id);
        }
        return order;
    }

    private @Nullable AssetSettings findAsset(String symbolOrId) {
        AssetSettings byId = assets.get(symbolOrId);
        return byId != null ? byId : assets.get(normalize(symbolOrId));
    }

    private AssetSettings requireAsset(@Nullable String symbol) {
        if (symbol == null || symbol.isBlank()) {
            throw MockApiException.unprocessable("symbol is required");
        }
        AssetSettings asset = findAsset(symbol);
        if (asset == null) {
            throw MockApiException.unprocessable("asset " + symbol + " not found");
        }
        return asset;
    }

    private static <T> T parse(@Nullable String value, String field, java.util.function.Function<String, T> parser) {
        if (value == null) {
            throw MockApiException.unprocessable(field + " is required");
        }
        try {
            return parser.apply(value);
        } catch (IllegalArgumentException e) {
            throw MockApiException.unprocessable("invalid " + field + " " + value);
        }
    }

    private static AssetDto toDto(AssetSettings asset) {
        return new AssetDto(
                asset.getId(),
                "crypto",
                "ALPACA",
                asset.getSymbol(),
                asset.getSymbol() + " pair",
                "active",
                true,
                false,
                false,
                false,
                true,
                Decimals.str(asset.getMinOrderSize()),
                Decimals.str(asset.getMinTradeIncrement()),
                Decimals.str(asset.getPriceIncrement()));
    }

    /** {@code BTC/USD}, {@code btc-usd} and {@code BTCUSD} all become {@code BTCUSD}. */
    static String normalize(String symbol) {
        return symbol.replace("/", "").replace("-", "").toUpperCase(Locale.ROOT);
    }

    private static boolean isMultiple(BigDecimal value, BigDecimal increment) {
        return increment.signum() <= 0 || value.remainder(increment).signum() == 0;
    }

    private static BigDecimal floor(BigDecimal value, BigDecimal increment) {
        if (increment.signum() <= 0) {
            return value;
        }
        return value.divide(increment, 0, RoundingMode.DOWN).multiply(increment);
    }

    /** A position: quantity and average entry price (fees included in the cost). */
    private static final class Holding {

        BigDecimal qty;
        BigDecimal avgEntryPrice;

        Holding(BigDecimal qty, BigDecimal avgEntryPrice) {
            this.qty = qty;
            this.avgEntryPrice = avgEntryPrice;
        }
    }

    private record ActivityRecord(Instant time, long sequence, ActivityDto dto) {}
}
