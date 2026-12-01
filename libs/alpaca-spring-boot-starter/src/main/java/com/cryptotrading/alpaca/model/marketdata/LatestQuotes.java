package com.cryptotrading.alpaca.model.marketdata;

import java.util.Map;

/** {@code GET /v1beta3/crypto/us/latest/quotes}, by Alpaca symbol. */
public record LatestQuotes(Map<String, Quote> quotes) {}
