package com.cryptotrading.strategy.model.dto;

import com.cryptotrading.strategy.model.enums.BarTimeframe;
import java.math.BigDecimal;
import java.time.Instant;

/**
 * A bar for a running instance, live (Kafka) or read from market-data's history. Until the bar ends its values
 * change: a later bar with the same start replaces it.
 *
 * @param symbol pair, e.g. {@code BTC/USD}
 * @param start start of the bar (inclusive), UTC
 */
public record BarData(
        String symbol,
        BarTimeframe timeframe,
        Instant start,
        BigDecimal open,
        BigDecimal high,
        BigDecimal low,
        BigDecimal close,
        BigDecimal volume) {}
