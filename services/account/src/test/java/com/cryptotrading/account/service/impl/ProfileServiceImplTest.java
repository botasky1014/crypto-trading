package com.cryptotrading.account.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.cryptotrading.account.converter.ProfileConverter;
import com.cryptotrading.account.converter.ProfileConverterImpl;
import com.cryptotrading.account.mapper.UserPreferenceMapper;
import com.cryptotrading.account.mapper.UserProfileMapper;
import com.cryptotrading.account.model.dto.MeResponse;
import com.cryptotrading.account.model.dto.PreferencesResponse;
import com.cryptotrading.account.model.dto.UpdatePreferencesRequest;
import com.cryptotrading.account.model.entity.UserPreference;
import com.cryptotrading.account.model.entity.UserProfile;
import com.cryptotrading.account.model.enums.FundingStatus;
import com.cryptotrading.account.model.enums.Language;
import com.cryptotrading.account.model.enums.PriceColor;
import com.cryptotrading.account.model.enums.Theme;
import com.cryptotrading.account.model.enums.UserStatus;
import com.cryptotrading.account.service.FundingService;
import com.cryptotrading.common.core.error.BusinessException;
import com.cryptotrading.common.core.error.CommonErrorCode;
import com.cryptotrading.common.web.security.CurrentUser;
import java.time.Instant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.PlatformTransactionManager;

@ExtendWith(MockitoExtension.class)
class ProfileServiceImplTest {

    static final String USER_ID = "8d3c5a4e-0b7f-4c1e-9a8b-2f6d1e0c3b4a";
    static final CurrentUser ALICE = new CurrentUser(USER_ID, "alice", "alice@example.com");
    static final Instant CREATED_AT = Instant.parse("2026-11-30T08:00:00Z");

    @Mock
    UserProfileMapper profileMapper;

    @Mock
    UserPreferenceMapper preferenceMapper;

    @Mock
    FundingService fundingService;

    final ProfileConverter converter = new ProfileConverterImpl();

    ProfileServiceImpl service;

    @BeforeEach
    void setUp() {
        // The transaction is irrelevant here (no database); the template just runs the callback.
        service = new ProfileServiceImpl(
                profileMapper, preferenceMapper, converter, fundingService, mock(PlatformTransactionManager.class));
        lenient().when(fundingService.provision(USER_ID)).thenReturn(FundingStatus.FUNDED);
    }

    static UserProfile storedProfile(String username, String email) {
        UserProfile profile = UserProfile.newActive(USER_ID, username, email);
        profile.setCreatedAt(CREATED_AT);
        profile.setVersion(0L);
        return profile;
    }

    static UserPreference storedPreference() {
        UserPreference preference = UserPreference.defaults(USER_ID);
        preference.setVersion(0L);
        return preference;
    }

    @Test
    void firstVisitCreatesProfileAndDefaultPreferences() {
        given(profileMapper.selectById(USER_ID)).willReturn(null, storedProfile("alice", "alice@example.com"));
        given(profileMapper.insertIfAbsent(any())).willReturn(1);
        given(preferenceMapper.selectById(USER_ID)).willReturn(null, storedPreference());
        given(preferenceMapper.insertIfAbsent(any())).willReturn(1);

        MeResponse me = service.getOrCreate(ALICE);

        ArgumentCaptor<UserProfile> profile = ArgumentCaptor.forClass(UserProfile.class);
        verify(profileMapper).insertIfAbsent(profile.capture());
        assertThat(profile.getValue().getUserId()).isEqualTo(USER_ID);
        assertThat(profile.getValue().getUsername()).isEqualTo("alice");
        assertThat(profile.getValue().getEmail()).isEqualTo("alice@example.com");
        assertThat(profile.getValue().getStatus()).isEqualTo(UserStatus.ACTIVE);
        ArgumentCaptor<UserPreference> preference = ArgumentCaptor.forClass(UserPreference.class);
        verify(preferenceMapper).insertIfAbsent(preference.capture());
        assertThat(preference.getValue().getPriceColor()).isEqualTo(PriceColor.RED_UP);
        assertThat(preference.getValue().getLanguage()).isNull();
        assertThat(preference.getValue().getTheme()).isNull();

        assertThat(me.userId()).isEqualTo(USER_ID);
        assertThat(me.status()).isEqualTo(UserStatus.ACTIVE);
        assertThat(me.createdAt()).isEqualTo(CREATED_AT);
        assertThat(me.preferences()).isEqualTo(new PreferencesResponse(null, null, PriceColor.RED_UP));
    }

    @Test
    void losingTheCreationRaceReturnsTheWinnersProfile() {
        // Another request inserted the profile between our select and insert.
        given(profileMapper.selectById(USER_ID)).willReturn(null, storedProfile("alice", "alice@example.com"));
        given(profileMapper.insertIfAbsent(any())).willReturn(0);
        given(preferenceMapper.selectById(USER_ID)).willReturn(storedPreference());

        MeResponse me = service.getOrCreate(ALICE);

        assertThat(me.userId()).isEqualTo(USER_ID);
        verify(preferenceMapper, never()).insertIfAbsent(any());
    }

    @Test
    void returningUserIsReadWithoutWrites() {
        given(profileMapper.selectById(USER_ID)).willReturn(storedProfile("alice", "alice@example.com"));
        given(preferenceMapper.selectById(USER_ID)).willReturn(storedPreference());

        service.getOrCreate(ALICE);

        verify(profileMapper, never()).insertIfAbsent(any());
        verify(profileMapper, never()).updateById(any(UserProfile.class));
        verify(preferenceMapper, never()).insertIfAbsent(any());
    }

    @Test
    void changedUsernameAndEmailAreCopiedFromTheToken() {
        given(profileMapper.selectById(USER_ID)).willReturn(storedProfile("alice-old", "old@example.com"));
        given(profileMapper.updateById(any(UserProfile.class))).willReturn(1);
        given(preferenceMapper.selectById(USER_ID)).willReturn(storedPreference());

        MeResponse me = service.getOrCreate(ALICE);

        ArgumentCaptor<UserProfile> updated = ArgumentCaptor.forClass(UserProfile.class);
        verify(profileMapper).updateById(updated.capture());
        assertThat(updated.getValue().getUsername()).isEqualTo("alice");
        assertThat(updated.getValue().getEmail()).isEqualTo("alice@example.com");
        assertThat(me.username()).isEqualTo("alice");
        assertThat(me.email()).isEqualTo("alice@example.com");
    }

    @Test
    void claimsMissingFromTheTokenKeepTheStoredValues() {
        given(profileMapper.selectById(USER_ID)).willReturn(storedProfile("alice", "alice@example.com"));
        given(preferenceMapper.selectById(USER_ID)).willReturn(storedPreference());

        MeResponse me = service.getOrCreate(new CurrentUser(USER_ID, null, null));

        verify(profileMapper, never()).updateById(any(UserProfile.class));
        assertThat(me.email()).isEqualTo("alice@example.com");
    }

    @Test
    void updatePreferencesReplacesAllFields() {
        given(profileMapper.selectById(USER_ID)).willReturn(storedProfile("alice", "alice@example.com"));
        UserPreference stored = storedPreference();
        stored.setLanguage(Language.ZH_CN);
        stored.setTheme(Theme.LIGHT);
        given(preferenceMapper.selectById(USER_ID)).willReturn(stored);
        given(preferenceMapper.updateById(any(UserPreference.class))).willReturn(1);

        PreferencesResponse result = service.updatePreferences(
                ALICE, new UpdatePreferencesRequest(Language.EN_US, null, PriceColor.GREEN_UP));

        assertThat(result).isEqualTo(new PreferencesResponse(Language.EN_US, null, PriceColor.GREEN_UP));
        ArgumentCaptor<UserPreference> updated = ArgumentCaptor.forClass(UserPreference.class);
        verify(preferenceMapper).updateById(updated.capture());
        assertThat(updated.getValue().getTheme()).isNull();
    }

    @Test
    void updatePreferencesOnFirstRequestCreatesTheProfileFirst() {
        given(profileMapper.selectById(USER_ID)).willReturn(null, storedProfile("alice", "alice@example.com"));
        given(profileMapper.insertIfAbsent(any())).willReturn(1);
        given(preferenceMapper.selectById(USER_ID)).willReturn(null, storedPreference());
        given(preferenceMapper.insertIfAbsent(any())).willReturn(1);
        given(preferenceMapper.updateById(any(UserPreference.class))).willReturn(1);

        PreferencesResponse result =
                service.updatePreferences(ALICE, new UpdatePreferencesRequest(null, Theme.DARK, PriceColor.RED_UP));

        verify(profileMapper).insertIfAbsent(any());
        assertThat(result.theme()).isEqualTo(Theme.DARK);
    }

    @Test
    void concurrentPreferenceChangeIsAConflict() {
        given(profileMapper.selectById(USER_ID)).willReturn(storedProfile("alice", "alice@example.com"));
        given(preferenceMapper.selectById(USER_ID)).willReturn(storedPreference());
        given(preferenceMapper.updateById(any(UserPreference.class))).willReturn(0);

        assertThatThrownBy(() ->
                        service.updatePreferences(ALICE, new UpdatePreferencesRequest(null, null, PriceColor.GREEN_UP)))
                .isInstanceOfSatisfying(
                        BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(CommonErrorCode.CONFLICT));
    }

    @Test
    void pendingProfileIsFundedAfterItIsStored() {
        given(profileMapper.selectById(USER_ID)).willReturn(storedProfile("alice", "alice@example.com"));
        given(preferenceMapper.selectById(USER_ID)).willReturn(storedPreference());
        given(fundingService.provision(USER_ID)).willReturn(FundingStatus.INSUFFICIENT_PLATFORM_FUNDS);

        MeResponse me = service.getOrCreate(ALICE);

        assertThat(me.fundingStatus()).isEqualTo(FundingStatus.INSUFFICIENT_PLATFORM_FUNDS);
        verify(fundingService).provision(USER_ID);
    }

    @Test
    void settledProfileIsNotFundedAgain() {
        UserProfile funded = storedProfile("alice", "alice@example.com");
        funded.setFundingStatus(FundingStatus.FUNDED);
        UserProfile insufficient = storedProfile("alice", "alice@example.com");
        insufficient.setFundingStatus(FundingStatus.INSUFFICIENT_PLATFORM_FUNDS);
        given(profileMapper.selectById(USER_ID)).willReturn(funded, insufficient);
        given(preferenceMapper.selectById(USER_ID)).willReturn(storedPreference());

        assertThat(service.getOrCreate(ALICE).fundingStatus()).isEqualTo(FundingStatus.FUNDED);
        assertThat(service.getOrCreate(ALICE).fundingStatus()).isEqualTo(FundingStatus.INSUFFICIENT_PLATFORM_FUNDS);

        verify(fundingService, never()).provision(any());
    }
}
