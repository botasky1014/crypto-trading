package com.cryptotrading.account.service.impl;

import com.cryptotrading.account.converter.ProfileConverter;
import com.cryptotrading.account.mapper.UserPreferenceMapper;
import com.cryptotrading.account.mapper.UserProfileMapper;
import com.cryptotrading.account.model.dto.MeResponse;
import com.cryptotrading.account.model.dto.PreferencesResponse;
import com.cryptotrading.account.model.dto.UpdatePreferencesRequest;
import com.cryptotrading.account.model.entity.UserPreference;
import com.cryptotrading.account.model.entity.UserProfile;
import com.cryptotrading.account.model.enums.FundingStatus;
import com.cryptotrading.account.service.FundingService;
import com.cryptotrading.account.service.ProfileService;
import com.cryptotrading.common.audit.Audited;
import com.cryptotrading.common.core.error.BusinessException;
import com.cryptotrading.common.core.error.CommonErrorCode;
import com.cryptotrading.common.web.security.CurrentUser;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class ProfileServiceImpl implements ProfileService {

    private static final Logger log = LoggerFactory.getLogger(ProfileServiceImpl.class);

    private final UserProfileMapper profileMapper;
    private final UserPreferenceMapper preferenceMapper;
    private final ProfileConverter converter;
    private final FundingService fundingService;
    private final TransactionTemplate transaction;

    public ProfileServiceImpl(
            UserProfileMapper profileMapper,
            UserPreferenceMapper preferenceMapper,
            ProfileConverter converter,
            FundingService fundingService,
            PlatformTransactionManager transactionManager) {
        this.profileMapper = profileMapper;
        this.preferenceMapper = preferenceMapper;
        this.converter = converter;
        this.fundingService = fundingService;
        this.transaction = new TransactionTemplate(transactionManager);
    }

    /**
     * The profile is created and committed first; only then is the account opened in ledger (design.md 5.1.1,
     * P4-T05), outside the transaction: a failing ledger never loses the profile, and the next visit tries again
     * while the status is PENDING.
     */
    @Override
    public MeResponse getOrCreate(CurrentUser user) {
        MeResponse me = Objects.requireNonNull(transaction.execute(status -> {
            UserProfile profile = ensureProfile(user);
            UserPreference preference = ensurePreference(user.id());
            return converter.toMeResponse(profile, preference);
        }));
        if (me.fundingStatus() != FundingStatus.PENDING) {
            return me;
        }
        FundingStatus funding = fundingService.provision(user.id());
        return new MeResponse(
                me.userId(), me.username(), me.email(), me.status(), funding, me.createdAt(), me.preferences());
    }

    @Override
    public long registeredUsers() {
        return profileMapper.selectCount(null);
    }

    @Override
    @Transactional
    @Audited(action = "PROFILE_UPDATE", resourceType = ProfileSnapshots.USER_PROFILE, resourceId = "#user.id()")
    public PreferencesResponse updatePreferences(CurrentUser user, UpdatePreferencesRequest request) {
        ensureProfile(user);
        UserPreference preference = ensurePreference(user.id());
        preference.setLanguage(request.language());
        preference.setTheme(request.theme());
        preference.setPriceColor(request.priceColor());
        if (preferenceMapper.updateById(preference) == 0) {
            // Optimistic lock: another request changed the preferences after they were read.
            throw new BusinessException(CommonErrorCode.CONFLICT, "Preferences were changed by another request; retry");
        }
        return converter.toPreferencesResponse(preference);
    }

    /**
     * Returns the profile, creating it on the user's first request. The insert is a no-op when a
     * concurrent request created it first, so exactly one profile exists per user.
     */
    private UserProfile ensureProfile(CurrentUser user) {
        UserProfile existing = profileMapper.selectById(user.id());
        if (existing != null) {
            refreshIdentity(existing, user);
            return existing;
        }
        int created = profileMapper.insertIfAbsent(UserProfile.newActive(user.id(), user.username(), user.email()));
        if (created == 1) {
            log.info("Created profile for user {}", user.id());
        }
        return Objects.requireNonNull(profileMapper.selectById(user.id()), "profile exists after insertIfAbsent");
    }

    private UserPreference ensurePreference(String userId) {
        UserPreference existing = preferenceMapper.selectById(userId);
        if (existing != null) {
            return existing;
        }
        preferenceMapper.insertIfAbsent(UserPreference.defaults(userId));
        return Objects.requireNonNull(preferenceMapper.selectById(userId), "preference exists after insertIfAbsent");
    }

    /**
     * Copies a changed username / email from the token (users can edit them in Keycloak). A claim
     * missing from the token (e.g. no {@code email} scope) keeps the stored value.
     */
    private void refreshIdentity(UserProfile profile, CurrentUser user) {
        boolean changed = false;
        if (differs(user.username(), profile.getUsername())) {
            profile.setUsername(user.username());
            changed = true;
        }
        if (differs(user.email(), profile.getEmail())) {
            profile.setEmail(user.email());
            changed = true;
        }
        // A concurrent request may have refreshed it first (0 rows, optimistic lock); it wrote the
        // same values, so there is nothing to retry.
        if (changed && profileMapper.updateById(profile) == 1) {
            log.info("Refreshed username / email of user {}", user.id());
        }
    }

    private static boolean differs(@Nullable String fromToken, @Nullable String stored) {
        return fromToken != null && !fromToken.equals(stored);
    }
}
