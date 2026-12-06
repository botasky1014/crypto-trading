package com.cryptotrading.alpacamock.model.dto;

import java.time.Instant;
import java.util.List;

/** Order book of the market data API: bids {@code b} (best first), asks {@code a} (best first), time {@code t}. */
public record OrderbookDto(List<PriceLevelDto> b, List<PriceLevelDto> a, Instant t) {}
