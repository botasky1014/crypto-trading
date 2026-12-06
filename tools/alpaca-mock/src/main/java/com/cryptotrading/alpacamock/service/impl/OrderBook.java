package com.cryptotrading.alpacamock.service.impl;

import com.cryptotrading.alpacamock.config.MockJson;
import com.cryptotrading.alpacamock.model.dto.OrderbookDto;
import com.cryptotrading.alpacamock.model.dto.PriceLevelDto;
import com.cryptotrading.alpacamock.model.enums.OrderSide;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.TreeMap;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Order book of one pair, built from Alpaca's {@code o} messages: {@code r: true} replaces the book, otherwise
 * each level replaces the size at its price and size 0 removes the level. Matching takes liquidity out of
 * this copy; the next update of a level overwrites it again. Not thread-safe (guarded by the exchange).
 */
final class OrderBook {

    private final NavigableMap<BigDecimal, BigDecimal> bids = new TreeMap<>(Collections.reverseOrder());
    private final NavigableMap<BigDecimal, BigDecimal> asks = new TreeMap<>();
    private Instant time = Instant.EPOCH;

    void apply(JsonNode message) {
        if (message.path("r").asBoolean(false)) {
            bids.clear();
            asks.clear();
        }
        applySide(bids, message.path("b"));
        applySide(asks, message.path("a"));
        time = parseTime(message.path("t").asString(""), time);
    }

    void replace(List<PriceLevelDto> newBids, List<PriceLevelDto> newAsks, Instant at) {
        bids.clear();
        asks.clear();
        newBids.stream().filter(l -> l.s().signum() > 0).forEach(l -> bids.put(l.p(), l.s()));
        newAsks.stream().filter(l -> l.s().signum() > 0).forEach(l -> asks.put(l.p(), l.s()));
        time = at;
    }

    /** Levels an order of this side trades against, best first. */
    NavigableMap<BigDecimal, BigDecimal> opposite(OrderSide side) {
        return side == OrderSide.BUY ? asks : bids;
    }

    /** Removes size from a level after a fill. */
    void consume(OrderSide takerSide, BigDecimal price, BigDecimal qty) {
        NavigableMap<BigDecimal, BigDecimal> levels = opposite(takerSide);
        BigDecimal size = levels.get(price);
        if (size == null) {
            return;
        }
        BigDecimal left = size.subtract(qty);
        if (left.signum() <= 0) {
            levels.remove(price);
        } else {
            levels.put(price, left);
        }
    }

    Map.@Nullable Entry<BigDecimal, BigDecimal> bestBid() {
        return bids.firstEntry();
    }

    Map.@Nullable Entry<BigDecimal, BigDecimal> bestAsk() {
        return asks.firstEntry();
    }

    /** Mid price, or the one side that exists, or null for an empty book. */
    @Nullable
    BigDecimal mid() {
        Map.Entry<BigDecimal, BigDecimal> bid = bids.firstEntry();
        Map.Entry<BigDecimal, BigDecimal> ask = asks.firstEntry();
        if (bid != null && ask != null) {
            return bid.getKey().add(ask.getKey()).divide(BigDecimal.TWO);
        }
        if (bid != null) {
            return bid.getKey();
        }
        return ask == null ? null : ask.getKey();
    }

    boolean isEmpty() {
        return bids.isEmpty() && asks.isEmpty();
    }

    Instant time() {
        return time;
    }

    OrderbookDto toDto() {
        return new OrderbookDto(levels(bids), levels(asks), time);
    }

    /** The whole book as an Alpaca {@code o} message with {@code r: true}. */
    ObjectNode toSnapshotMessage(String symbol) {
        ObjectNode message = MockJson.MAPPER.createObjectNode();
        message.put("T", "o");
        message.put("S", symbol);
        message.put("t", time.toString());
        message.set("b", levelsNode(bids));
        message.set("a", levelsNode(asks));
        message.put("r", true);
        return message;
    }

    private static void applySide(NavigableMap<BigDecimal, BigDecimal> side, JsonNode levels) {
        for (JsonNode level : levels) {
            BigDecimal price = level.path("p").decimalValue();
            BigDecimal size = level.path("s").decimalValue();
            if (size.signum() <= 0) {
                side.remove(price);
            } else {
                side.put(price, size);
            }
        }
    }

    private static List<PriceLevelDto> levels(NavigableMap<BigDecimal, BigDecimal> side) {
        List<PriceLevelDto> result = new ArrayList<>(side.size());
        side.forEach((price, size) -> result.add(new PriceLevelDto(price, size)));
        return result;
    }

    private static ArrayNode levelsNode(NavigableMap<BigDecimal, BigDecimal> side) {
        ArrayNode array = MockJson.MAPPER.createArrayNode();
        side.forEach((price, size) -> {
            ObjectNode level = array.addObject();
            level.put("p", price);
            level.put("s", size);
        });
        return array;
    }

    static Instant parseTime(String text, Instant fallback) {
        try {
            return text.isEmpty() ? fallback : Instant.parse(text);
        } catch (RuntimeException e) {
            return fallback;
        }
    }
}
