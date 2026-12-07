package com.cryptotrading.account.converter;

import com.cryptotrading.account.model.dto.MeResponse;
import com.cryptotrading.account.model.dto.PreferencesResponse;
import com.cryptotrading.account.model.entity.UserPreference;
import com.cryptotrading.account.model.entity.UserProfile;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.MappingConstants;

@Mapper(componentModel = MappingConstants.ComponentModel.SPRING)
public interface ProfileConverter {

    @Mapping(target = "userId", source = "profile.userId")
    @Mapping(target = "username", source = "profile.username")
    @Mapping(target = "email", source = "profile.email")
    @Mapping(target = "status", source = "profile.status")
    @Mapping(target = "fundingStatus", source = "profile.fundingStatus")
    @Mapping(target = "createdAt", source = "profile.createdAt")
    @Mapping(target = "preferences", source = "preference")
    MeResponse toMeResponse(UserProfile profile, UserPreference preference);

    PreferencesResponse toPreferencesResponse(UserPreference preference);
}
