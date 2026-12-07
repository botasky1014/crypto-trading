package com.cryptotrading.account.model.dto;

import com.cryptotrading.account.model.enums.FundingStatus;
import com.cryptotrading.account.model.enums.UserStatus;
import java.time.Instant;
import org.jspecify.annotations.Nullable;

/**
 * The current user's profile and preferences ({@code GET /api/me}).
 *
 * @param userId Keycloak {@code sub}
 * @param createdAt when the profile was created (first visit)
 * @param fundingStatus whether the opening USD was allocated (design.md 5.1.1)
 */
public record MeResponse(
        String userId,
        @Nullable String username,
        @Nullable String email,
        UserStatus status,
        FundingStatus fundingStatus,
        Instant createdAt,
        PreferencesResponse preferences) {}
