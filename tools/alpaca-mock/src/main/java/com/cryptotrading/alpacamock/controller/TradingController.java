package com.cryptotrading.alpacamock.controller;

import com.cryptotrading.alpacamock.model.dto.AccountDto;
import com.cryptotrading.alpacamock.model.dto.ActivityDto;
import com.cryptotrading.alpacamock.model.dto.AssetDto;
import com.cryptotrading.alpacamock.model.dto.OrderDto;
import com.cryptotrading.alpacamock.model.dto.PlaceOrderBody;
import com.cryptotrading.alpacamock.model.dto.PositionDto;
import com.cryptotrading.alpacamock.service.ExchangeService;
import com.cryptotrading.alpacamock.service.FaultService;
import com.cryptotrading.alpacamock.service.MockApiException;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Alpaca Trading API v2, the endpoints the platform uses (paths and parameters as documented). */
@RestController
@RequestMapping("/v2")
public class TradingController {

    private final ExchangeService exchange;
    private final FaultService faults;

    public TradingController(ExchangeService exchange, FaultService faults) {
        this.exchange = exchange;
        this.faults = faults;
    }

    @GetMapping("/account")
    public AccountDto account() {
        return exchange.account();
    }

    @GetMapping("/assets")
    public List<AssetDto> assets(
            @RequestParam(name = "status", required = false) @Nullable String status,
            @RequestParam(name = "asset_class", required = false) @Nullable String assetClass) {
        if (assetClass != null && !assetClass.equals("crypto")) {
            return List.of();
        }
        return exchange.assets(status);
    }

    /** The symbol may come as {@code BTC%2FUSD} (one path segment), {@code BTCUSD} or {@code BTC-USD}. */
    @GetMapping("/assets/{symbolOrAssetId}")
    public AssetDto asset(@PathVariable String symbolOrAssetId) {
        return exchange.asset(symbolOrAssetId);
    }

    @PostMapping("/orders")
    public OrderDto placeOrder(@RequestBody PlaceOrderBody body) {
        if (faults.nextOrderRejected()) {
            // Injected fault reject_rate: refused like Alpaca refuses an order, nothing is created.
            throw MockApiException.forbidden("insufficient balance (injected fault reject_rate)");
        }
        return exchange.placeOrder(body);
    }

    @GetMapping("/orders")
    public List<OrderDto> orders(
            @RequestParam(name = "status", defaultValue = "open") String status,
            @RequestParam(name = "limit", defaultValue = "50") int limit,
            @RequestParam(name = "direction", defaultValue = "desc") String direction,
            @RequestParam(name = "symbols", required = false) @Nullable String symbols) {
        return exchange.orders(status, limit, ascending(direction), split(symbols));
    }

    @GetMapping("/orders/{orderId}")
    public OrderDto order(@PathVariable String orderId) {
        return exchange.order(parseOrderId(orderId));
    }

    @GetMapping("/orders:by_client_order_id")
    public OrderDto orderByClientOrderId(@RequestParam("client_order_id") String clientOrderId) {
        return exchange.orderByClientOrderId(clientOrderId);
    }

    @DeleteMapping("/orders/{orderId}")
    public ResponseEntity<Void> cancelOrder(@PathVariable String orderId) {
        exchange.cancelOrder(parseOrderId(orderId));
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/positions")
    public List<PositionDto> positions() {
        return exchange.positions();
    }

    @GetMapping("/account/activities")
    public List<ActivityDto> activities(
            @RequestParam(name = "activity_types", required = false) @Nullable String types,
            @RequestParam(name = "after", required = false) @Nullable Instant after,
            @RequestParam(name = "until", required = false) @Nullable Instant until,
            @RequestParam(name = "direction", defaultValue = "desc") String direction,
            @RequestParam(name = "page_size", defaultValue = "100") int pageSize,
            @RequestParam(name = "page_token", required = false) @Nullable String pageToken) {
        return exchange.activities(split(types), after, until, ascending(direction), pageSize, pageToken);
    }

    @GetMapping("/account/activities/{activityType}")
    public List<ActivityDto> activitiesOfType(
            @PathVariable String activityType,
            @RequestParam(name = "after", required = false) @Nullable Instant after,
            @RequestParam(name = "until", required = false) @Nullable Instant until,
            @RequestParam(name = "direction", defaultValue = "desc") String direction,
            @RequestParam(name = "page_size", defaultValue = "100") int pageSize,
            @RequestParam(name = "page_token", required = false) @Nullable String pageToken) {
        return exchange.activities(Set.of(activityType), after, until, ascending(direction), pageSize, pageToken);
    }

    static boolean ascending(String direction) {
        return switch (direction) {
            case "asc" -> true;
            case "desc" -> false;
            default -> throw MockApiException.unprocessable("invalid direction " + direction);
        };
    }

    static @Nullable Set<String> split(@Nullable String commaSeparated) {
        if (commaSeparated == null || commaSeparated.isBlank()) {
            return null;
        }
        return Arrays.stream(commaSeparated.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .collect(Collectors.toCollection(java.util.LinkedHashSet::new));
    }

    private static UUID parseOrderId(String orderId) {
        try {
            return UUID.fromString(orderId);
        } catch (IllegalArgumentException e) {
            throw MockApiException.notFound("order not found for " + orderId);
        }
    }
}
