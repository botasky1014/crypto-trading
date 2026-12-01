package com.cryptotrading.alpaca.model.marketdata;

import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * One page of historical bars, by Alpaca symbol ({@code BTC/USD}). {@code nextPageToken} is null on the
 * last page.
 */
public record BarsPage(
        Map<String, List<Bar>> bars, @Nullable String nextPageToken) {}
