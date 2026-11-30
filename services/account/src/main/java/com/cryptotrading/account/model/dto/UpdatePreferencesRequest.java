package com.cryptotrading.account.model.dto;

import com.cryptotrading.account.model.enums.Language;
import com.cryptotrading.account.model.enums.PriceColor;
import com.cryptotrading.account.model.enums.Theme;
import jakarta.validation.constraints.NotNull;
import org.jspecify.annotations.Nullable;

/**
 * Body of {@code PUT /api/me/preferences}: replaces all preferences. Unknown enum values are
 * rejected with 400.
 *
 * @param language {@code zh-CN} / {@code en-US}; {@code null} or missing = follow the browser
 * @param theme {@code LIGHT} / {@code DARK}; {@code null} or missing = follow the system
 * @param priceColor {@code RED_UP} / {@code GREEN_UP}; required (enforced by bean validation)
 */
public record UpdatePreferencesRequest(
        @Nullable Language language,
        @Nullable Theme theme,
        @NotNull PriceColor priceColor) {}
