package com.cryptotrading.account.service;

import com.cryptotrading.account.model.dto.MeResponse;
import com.cryptotrading.account.model.dto.PreferencesResponse;
import com.cryptotrading.account.model.dto.UpdatePreferencesRequest;
import com.cryptotrading.common.web.security.CurrentUser;

public interface ProfileService {

    /**
     * The user's profile and preferences. On the first call for a user, creates both
     * (idempotent: concurrent first calls create exactly one profile). Refreshes the stored
     * username / email when they changed in Keycloak.
     */
    MeResponse getOrCreate(CurrentUser user);

    /**
     * Replaces the user's preferences; creates the profile first if this is the user's first
     * request.
     */
    PreferencesResponse updatePreferences(CurrentUser user, UpdatePreferencesRequest request);

    /** The number of user profiles (registered users, metric {@code account_users_registered}). */
    long registeredUsers();
}
