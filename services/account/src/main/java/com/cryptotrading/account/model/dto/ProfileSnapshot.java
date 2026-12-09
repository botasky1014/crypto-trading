package com.cryptotrading.account.model.dto;

import com.cryptotrading.account.model.enums.FundingStatus;
import com.cryptotrading.account.model.enums.Language;
import com.cryptotrading.account.model.enums.PriceColor;
import com.cryptotrading.account.model.enums.Theme;
import com.cryptotrading.account.model.enums.UserStatus;
import org.jspecify.annotations.Nullable;

/** Audit snapshot of resource type {@code USER_PROFILE}: the profile with its funding status and preferences. */
public record ProfileSnapshot(
        String userId,
        @Nullable String username,
        @Nullable String email,
        UserStatus status,
        FundingStatus fundingStatus,
        @Nullable Language language,
        @Nullable Theme theme,
        @Nullable PriceColor priceColor) {}
