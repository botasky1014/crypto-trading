package com.cryptotrading.marketdata.push;

import com.cryptotrading.events.ledger.BalanceChanged;
import com.cryptotrading.events.marketdata.Bar;
import com.cryptotrading.events.marketdata.MarketTrade;
import com.cryptotrading.events.marketdata.OrderBookSnapshot;
import com.cryptotrading.events.marketdata.PriceLevel;
import com.cryptotrading.events.order.OrderEvent;
import com.cryptotrading.marketdata.model.enums.BarTimeframe;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Collection;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Messages of the browser protocol (design.md 7.3). Amounts are plain decimal strings without trailing zeros, times
 * are epoch milliseconds.
 */
@Component
public class PushFrames {

    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

    private static final JsonMapper QUOTER = JsonMapper.builder().build();

    private final JsonMapper json;

    public PushFrames(JsonMapper json) {
        this.json = json;
    }

    /**
     * {@code {"ch":"ticker:BTC/USD","data":{"p":"97123.5","chg24h":"0.5831","ts":...}}}: {@code chg24h} is the
     * 24-hour change in percent with 4 decimals, like {@code changePercent24h} of the snapshot API; null while the
     * reference price is unknown.
     */
    Frame ticker(MarketTrade trade, @Nullable BigDecimal open24h) {
        String channel = Channels.ticker(trade.getSymbol());
        ObjectNode data = json.createObjectNode();
        data.put("p", plain(trade.getPrice()));
        if (open24h != null && open24h.signum() != 0) {
            data.put(
                    "chg24h",
                    trade.getPrice()
                            .subtract(open24h)
                            .multiply(HUNDRED)
                            .divide(open24h, 4, RoundingMode.HALF_EVEN)
                            .toPlainString());
        } else {
            data.putNull("chg24h");
        }
        data.put("ts", trade.getTime().toEpochMilli());
        return new Frame(channel, message(channel, data), Frame.Kind.TICKER, trade.getSymbol(), trade.getTime());
    }

    /**
     * One trade of {@code trades:<symbol>}: {@code {"p":"97123.5","s":"0.01","side":"BUY","ts":...}}; {@code side} is
     * the taker's side ({@code BUY} / {@code SELL}), null when Alpaca does not say. Sent in lists, see {@link
     * PushSession}.
     */
    Frame trade(MarketTrade trade) {
        ObjectNode data = json.createObjectNode();
        data.put("p", plain(trade.getPrice()));
        data.put("s", plain(trade.getSize()));
        if (trade.getTakerSide() == null) {
            data.putNull("side");
        } else {
            data.put("side", trade.getTakerSide().name());
        }
        data.put("ts", trade.getTime().toEpochMilli());
        return new Frame(
                Channels.trades(trade.getSymbol()),
                json.writeValueAsString(data),
                Frame.Kind.TRADES,
                trade.getSymbol(),
                trade.getTime());
    }

    /** A JSON string literal. */
    static String quote(String value) {
        return QUOTER.writeValueAsString(value);
    }

    /** {@code {"ch":"book:BTC/USD","data":{"bids":[["97120","0.5"]],"asks":[["97125","0.3"]],"ts":...}}}. */
    Frame book(OrderBookSnapshot snapshot) {
        String channel = Channels.book(snapshot.getSymbol());
        ObjectNode data = json.createObjectNode();
        data.set("bids", levels(snapshot.getBids()));
        data.set("asks", levels(snapshot.getAsks()));
        data.put("ts", snapshot.getTime().toEpochMilli());
        return new Frame(channel, message(channel, data), Frame.Kind.BOOK, snapshot.getSymbol(), snapshot.getTime());
    }

    /**
     * {@code {"ch":"bars:BTC/USD:5m","data":{"t":...,"o":"...","h":"...","l":"...","c":"...","v":"..."}}}: {@code t}
     * is the start of the bar. A bar of the current window is sent again whenever it changes.
     */
    Frame bar(Bar bar) {
        String channel = Channels.bars(bar.getSymbol(), BarTimeframe.fromEvent(bar.getTimeframe()));
        ObjectNode data = json.createObjectNode();
        data.put("t", bar.getStartTime().toEpochMilli());
        data.put("o", plain(bar.getOpen()));
        data.put("h", plain(bar.getHigh()));
        data.put("l", plain(bar.getLow()));
        data.put("c", plain(bar.getClose()));
        data.put("v", plain(bar.getVolume()));
        return new Frame(channel, message(channel, data), Frame.Kind.BARS, bar.getSymbol(), null);
    }

    /** {@code {"op":"pong"}}. */
    Frame pong() {
        ObjectNode node = json.createObjectNode();
        node.put("op", "pong");
        return Frame.control("pong", json.writeValueAsString(node));
    }

    /**
     * {@code {"op":"error","code":"INVALID_CHANNEL","channels":[...]}}: the request was not (completely) carried out.
     * Codes: {@code INVALID_MESSAGE}, {@code INVALID_CHANNEL}, {@code TOO_MANY_CHANNELS}.
     */
    Frame error(String code, Collection<String> channels) {
        ObjectNode node = json.createObjectNode();
        node.put("op", "error");
        node.put("code", code);
        if (!channels.isEmpty()) {
            ArrayNode array = node.putArray("channels");
            channels.forEach(array::add);
        }
        return Frame.control("error", json.writeValueAsString(node));
    }

    /**
     * {@code {"ch":"user:balances","data":{"asset":"USD","available":"512.3","frozen":"0","ts":...}}}: a balance after
     * a ledger posting (design.md 7.3; {@code frozen} and {@code ts} besides the documented fields, the frontend's
     * balance list shows both). {@code ts} is when ledger changed it.
     */
    String balance(BalanceChanged event) {
        ObjectNode data = json.createObjectNode();
        data.put("asset", event.getAsset());
        data.put("available", plain(event.getAvailable()));
        data.put("frozen", plain(event.getFrozen()));
        data.put("ts", event.getOccurredAt().toEpochMilli());
        return message(Channels.USER_BALANCES, data);
    }

    /**
     * {@code {"ch":"user:orders","data":{"orderId":42,"symbol":"BTC/USD","side":"BUY","type":"LIMIT",
     * "eventType":"OrderFilled","status":"FILLED","filledQty":"0.001","avgFillPrice":"97000","fillQty":"0.001",
     * "fillPrice":"97000","rejectReason":null,"ts":...}}}: an order change from order.events (design.md 7.3, fields
     * decided 2026-12-08, P5-T09). {@code fill*} only for OrderFilled, {@code rejectReason} only for OrderRejected;
     * {@code ts} is when order produced the event.
     */
    String order(OrderEvent event) {
        ObjectNode data = json.createObjectNode();
        data.put("orderId", event.getOrderId());
        data.put("symbol", event.getSymbol());
        data.put("side", event.getSide());
        data.put("type", event.getType());
        data.put("eventType", event.getEventType());
        data.put("status", event.getStatus());
        data.put("filledQty", plain(event.getFilledQty()));
        data.put("avgFillPrice", plainOrNull(event.getAvgFillPrice()));
        data.put("fillQty", plainOrNull(event.getFillQty()));
        data.put("fillPrice", plainOrNull(event.getFillPrice()));
        data.put("rejectReason", event.getRejectReason());
        data.put("ts", event.getOccurredAt().toEpochMilli());
        return message(Channels.USER_ORDERS, data);
    }

    private String message(String channel, ObjectNode data) {
        ObjectNode node = json.createObjectNode();
        node.put("ch", channel);
        node.set("data", data);
        return json.writeValueAsString(node);
    }

    private ArrayNode levels(List<PriceLevel> levels) {
        ArrayNode array = json.createArrayNode();
        for (PriceLevel level : levels) {
            array.addArray().add(plain(level.getPrice())).add(plain(level.getSize()));
        }
        return array;
    }

    private static @Nullable String plainOrNull(@Nullable BigDecimal value) {
        return value == null ? null : plain(value);
    }

    private static String plain(BigDecimal value) {
        return value.stripTrailingZeros().toPlainString();
    }
}
