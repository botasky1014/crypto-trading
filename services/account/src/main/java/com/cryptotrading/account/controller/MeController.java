package com.cryptotrading.account.controller;

import com.cryptotrading.account.model.dto.MeResponse;
import com.cryptotrading.account.model.dto.PreferencesResponse;
import com.cryptotrading.account.model.dto.UpdatePreferencesRequest;
import com.cryptotrading.account.service.ProfileService;
import com.cryptotrading.common.web.security.CurrentUser;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** The current user (design.md 7.1). The user is always the token's {@code sub}. */
@RestController
@RequestMapping("/api/me")
@Tag(name = "me", description = "Current user's profile and preferences")
public class MeController {

    private final ProfileService profileService;

    public MeController(ProfileService profileService) {
        this.profileService = profileService;
    }

    @GetMapping
    @Operation(summary = "Current user's profile and preferences; creates the profile on the first call")
    public MeResponse me() {
        return profileService.getOrCreate(CurrentUser.get());
    }

    @PutMapping("/preferences")
    @Operation(summary = "Replace the current user's language, theme and price color preferences")
    public PreferencesResponse updatePreferences(@Valid @RequestBody UpdatePreferencesRequest request) {
        return profileService.updatePreferences(CurrentUser.get(), request);
    }
}
