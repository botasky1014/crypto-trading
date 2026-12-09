package com.cryptotrading.account.controller;

import com.cryptotrading.account.model.dto.MeResponse;
import com.cryptotrading.account.model.dto.PreferencesResponse;
import com.cryptotrading.account.model.dto.ResetInfoResponse;
import com.cryptotrading.account.model.dto.ResetResponse;
import com.cryptotrading.account.model.dto.UpdatePreferencesRequest;
import com.cryptotrading.account.service.ProfileService;
import com.cryptotrading.account.service.ResetService;
import com.cryptotrading.common.web.security.CurrentUser;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** The current user (design.md 7.1). The user is always the token's {@code sub}. */
@RestController
@RequestMapping("/api/me")
@Tag(name = "me", description = "Current user's profile and preferences")
public class MeController {

    private final ProfileService profileService;
    private final ResetService resetService;

    public MeController(ProfileService profileService, ResetService resetService) {
        this.profileService = profileService;
        this.resetService = resetService;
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

    @PostMapping("/reset")
    @ResponseStatus(HttpStatus.ACCEPTED)
    @Operation(
            summary = "Reset my account to the opening USD (once per 24 hours)",
            description = "202 at once: the reset runs in the background (open orders canceled, other assets sold,"
                    + " USD back to the opening amount) and ends with the push notice RESET_DONE. A running reset is"
                    + " returned as it is. 429 RESET_TOO_SOON with nextAvailableAt, 409 ACCOUNT_NOT_OPENED.")
    public ResetResponse reset() {
        return resetService.start(CurrentUser.get().id());
    }

    @GetMapping("/reset")
    @Operation(summary = "My latest reset and when the next one is allowed")
    public ResetInfoResponse resetInfo() {
        return resetService.info(CurrentUser.get().id());
    }
}
