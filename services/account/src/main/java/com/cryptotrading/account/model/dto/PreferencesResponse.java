package com.cryptotrading.account.model.dto;

import com.cryptotrading.account.model.enums.Language;
import com.cryptotrading.account.model.enums.PriceColor;
import com.cryptotrading.account.model.enums.Theme;
import org.jspecify.annotations.Nullable;

/**
 * UI preferences.
 *
 * @param language {@code null} until the user picks one (the frontend follows the browser)
 * @param theme {@code null} until the user picks one (the frontend follows the system theme)
 * @param priceColor which color marks rising prices; {@code RED_UP} by default
 */
public record PreferencesResponse(
        @Nullable Language language, @Nullable Theme theme, PriceColor priceColor) {}
