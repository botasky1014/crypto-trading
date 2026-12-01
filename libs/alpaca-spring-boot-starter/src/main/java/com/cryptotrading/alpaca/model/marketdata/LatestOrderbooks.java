package com.cryptotrading.alpaca.model.marketdata;

import java.util.Map;

/** {@code GET /v1beta3/crypto/us/latest/orderbooks}, by Alpaca symbol. */
public record LatestOrderbooks(Map<String, Orderbook> orderbooks) {}
