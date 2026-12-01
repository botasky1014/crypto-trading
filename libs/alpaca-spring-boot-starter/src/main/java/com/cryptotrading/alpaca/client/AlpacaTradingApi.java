package com.cryptotrading.alpaca.client;

import com.cryptotrading.alpaca.model.Symbol;
import com.cryptotrading.alpaca.model.trading.Account;
import com.cryptotrading.alpaca.model.trading.Activity;
import com.cryptotrading.alpaca.model.trading.Asset;
import com.cryptotrading.alpaca.model.trading.Order;
import com.cryptotrading.alpaca.model.trading.PlaceOrderRequest;
import com.cryptotrading.alpaca.model.trading.Position;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.service.annotation.DeleteExchange;
import org.springframework.web.service.annotation.GetExchange;
import org.springframework.web.service.annotation.HttpExchange;
import org.springframework.web.service.annotation.PostExchange;

/**
 * Alpaca Trading API (paper), the calls this project uses. Created by {@link AlpacaClientFactory}.
 *
 * <p>Errors: {@link com.cryptotrading.alpaca.error.AlpacaRejectedException} (4xx, 404 as
 * {@link com.cryptotrading.alpaca.error.AlpacaNotFoundException}),
 * {@link com.cryptotrading.alpaca.error.AlpacaRateLimitedException} (429) and
 * {@link com.cryptotrading.alpaca.error.AlpacaUnavailableException} (5xx, I/O errors, timeouts).
 */
@HttpExchange("/v2")
public interface AlpacaTradingApi {

    @GetExchange("/account")
    Account getAccount();

    /** Assets of one class, e.g. {@code crypto} / {@code active}. */
    @GetExchange("/assets")
    List<Asset> listAssets(@RequestParam("asset_class") String assetClass, @RequestParam("status") String status);

    /** Tradable and non-tradable crypto pairs that are active. */
    default List<Asset> listCryptoAssets() {
        return listAssets("crypto", "active");
    }

    /** One asset by symbol or asset ID; the slash of a pair is URL-encoded ({@code BTC%2FUSD}). */
    @GetExchange("/assets/{symbolOrAssetId}")
    Asset getAsset(@PathVariable String symbolOrAssetId);

    default Asset getAsset(Symbol symbol) {
        return getAsset(symbol.value());
    }

    @PostExchange("/orders")
    Order placeOrder(@RequestBody PlaceOrderRequest request);

    @GetExchange("/orders/{orderId}")
    Order getOrder(@PathVariable UUID orderId);

    @GetExchange("/orders:by_client_order_id")
    Order getOrderByClientOrderId(@RequestParam("client_order_id") String clientOrderId);

    /**
     * Requests the cancelation (HTTP 204); the final state arrives as a trade update. An order that is no
     * longer cancelable is rejected with 422.
     */
    @DeleteExchange("/orders/{orderId}")
    void cancelOrder(@PathVariable UUID orderId);

    /** Open orders, newest first (at most 500, Alpaca's maximum). */
    @GetExchange("/orders?status=open&limit=500&direction=desc")
    List<Order> listOpenOrders();

    @GetExchange("/positions")
    List<Position> listPositions();

    /**
     * Activities of one type (e.g. {@link Activity#CRYPTO_FEE}), newest first, at most 100 per page. The
     * next page starts after the ID of the last activity ({@code pageToken}).
     */
    @GetExchange("/account/activities/{activityType}?direction=desc&page_size=100")
    List<Activity> listActivities(
            @PathVariable String activityType,
            @RequestParam(name = "after", required = false) @Nullable Instant after,
            @RequestParam(name = "until", required = false) @Nullable Instant until,
            @RequestParam(name = "page_token", required = false) @Nullable String pageToken);
}
