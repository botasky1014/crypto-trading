package com.cryptotrading.alpacamock.model.dto;

import java.util.Map;

/** {@code GET /v1beta3/crypto/us/latest/orderbooks}. */
public record LatestOrderbooksResponse(Map<String, OrderbookDto> orderbooks) {}
