package com.cryptotrading.alpacamock.model;

import java.math.BigDecimal;
import org.jspecify.annotations.Nullable;

/** Number formatting of the Trading API, which sends decimals as JSON strings ({@code "qty": "0.02"}). */
public final class Decimals {

    private Decimals() {}

    /** Plain string without trailing zeros ({@code 2100}, not {@code 2.1E+3}). */
    public static String str(BigDecimal value) {
        BigDecimal stripped = value.stripTrailingZeros();
        return (stripped.signum() == 0 ? BigDecimal.ZERO : stripped).toPlainString();
    }

    public static @Nullable String strOrNull(@Nullable BigDecimal value) {
        return value == null ? null : str(value);
    }
}
