package com.cryptotrading.alpacamock.model.dto;

import java.util.Map;

/** {@code GET /v1beta3/crypto/us/latest/quotes}. */
public record LatestQuotesResponse(Map<String, QuoteDto> quotes) {}
