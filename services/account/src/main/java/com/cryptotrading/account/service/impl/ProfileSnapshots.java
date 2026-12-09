package com.cryptotrading.account.service.impl;

import com.cryptotrading.account.mapper.UserPreferenceMapper;
import com.cryptotrading.account.mapper.UserProfileMapper;
import com.cryptotrading.account.model.dto.ProfileSnapshot;
import com.cryptotrading.account.model.entity.UserPreference;
import com.cryptotrading.account.model.entity.UserProfile;
import com.cryptotrading.common.audit.AuditSnapshotProvider;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

/** Before / after snapshots of {@code USER_PROFILE} audit records (ACCOUNT_PROVISION, PROFILE_UPDATE). */
@Component
public class ProfileSnapshots implements AuditSnapshotProvider {

    /** Resource type of the user's profile; resource id = user id (Keycloak sub). */
    public static final String USER_PROFILE = "USER_PROFILE";

    private final UserProfileMapper profiles;
    private final UserPreferenceMapper preferences;

    public ProfileSnapshots(UserProfileMapper profiles, UserPreferenceMapper preferences) {
        this.profiles = profiles;
        this.preferences = preferences;
    }

    @Override
    public String resourceType() {
        return USER_PROFILE;
    }

    @Override
    public @Nullable Object snapshot(String resourceId) {
        UserProfile profile = profiles.selectById(resourceId);
        if (profile == null) {
            return null;
        }
        UserPreference preference = preferences.selectById(resourceId);
        return new ProfileSnapshot(
                Objects.requireNonNull(profile.getUserId()),
                profile.getUsername(),
                profile.getEmail(),
                profile.getStatus(),
                profile.getFundingStatus(),
                preference == null ? null : preference.getLanguage(),
                preference == null ? null : preference.getTheme(),
                preference == null ? null : preference.getPriceColor());
    }
}
