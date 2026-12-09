package com.cryptotrading.account.controller;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.cryptotrading.account.model.dto.MeResponse;
import com.cryptotrading.account.model.dto.PreferencesResponse;
import com.cryptotrading.account.model.dto.UpdatePreferencesRequest;
import com.cryptotrading.account.model.enums.FundingStatus;
import com.cryptotrading.account.model.enums.Language;
import com.cryptotrading.account.model.enums.PriceColor;
import com.cryptotrading.account.model.enums.Theme;
import com.cryptotrading.account.model.enums.UserStatus;
import com.cryptotrading.account.service.ProfileService;
import com.cryptotrading.account.service.ResetService;
import com.cryptotrading.common.web.security.CurrentUser;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.JwtRequestPostProcessor;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(MeController.class)
@TestPropertySource(locations = "classpath:no-nacos.properties")
class MeControllerTest {

    static final String USER_ID = "8d3c5a4e-0b7f-4c1e-9a8b-2f6d1e0c3b4a";
    static final CurrentUser ALICE = new CurrentUser(USER_ID, "alice", "alice@example.com");
    static final MediaType PROBLEM = MediaType.APPLICATION_PROBLEM_JSON;

    @Autowired
    MockMvc mockMvc;

    /** The reset endpoints (P6-T07) are tested in the integration tests. */
    @MockitoBean
    ResetService resetService;

    @MockitoBean
    ProfileService profileService;

    /** A Keycloak-like access token of alice (the mock stands in for a real JWT). */
    static JwtRequestPostProcessor alice() {
        return jwt().jwt(token ->
                token.subject(USER_ID).claim("preferred_username", "alice").claim("email", "alice@example.com"));
    }

    @Test
    void meReturnsProfileAndPreferencesOfTheTokenUser() throws Exception {
        given(profileService.getOrCreate(ALICE))
                .willReturn(new MeResponse(
                        USER_ID,
                        "alice",
                        "alice@example.com",
                        UserStatus.ACTIVE,
                        FundingStatus.INSUFFICIENT_PLATFORM_FUNDS,
                        Instant.parse("2026-11-30T08:00:00Z"),
                        new PreferencesResponse(null, null, PriceColor.RED_UP)));

        mockMvc.perform(get("/api/me").with(alice()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.userId").value(USER_ID))
                .andExpect(jsonPath("$.username").value("alice"))
                .andExpect(jsonPath("$.email").value("alice@example.com"))
                .andExpect(jsonPath("$.status").value("ACTIVE"))
                .andExpect(jsonPath("$.fundingStatus").value("INSUFFICIENT_PLATFORM_FUNDS"))
                .andExpect(jsonPath("$.createdAt").value("2026-11-30T08:00:00Z"))
                .andExpect(jsonPath("$.preferences.priceColor").value("RED_UP"))
                .andExpect(jsonPath("$.preferences.language").isEmpty())
                .andExpect(jsonPath("$.preferences.theme").isEmpty());
    }

    @Test
    void meWithoutTokenIsUnauthorizedProblem() throws Exception {
        mockMvc.perform(get("/api/me"))
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentTypeCompatibleWith(PROBLEM))
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"))
                .andExpect(jsonPath("$.status").value(401));
        verifyNoInteractions(profileService);
    }

    @Test
    void updatePreferencesReadsLanguageTagsAndEnums() throws Exception {
        UpdatePreferencesRequest expected =
                new UpdatePreferencesRequest(Language.EN_US, Theme.DARK, PriceColor.GREEN_UP);
        given(profileService.updatePreferences(ALICE, expected))
                .willReturn(new PreferencesResponse(Language.EN_US, Theme.DARK, PriceColor.GREEN_UP));

        mockMvc.perform(put("/api/me/preferences")
                        .with(alice())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"language": "en-US", "theme": "DARK", "priceColor": "GREEN_UP"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.language").value("en-US"))
                .andExpect(jsonPath("$.theme").value("DARK"))
                .andExpect(jsonPath("$.priceColor").value("GREEN_UP"));
    }

    @Test
    void updatePreferencesAcceptsNullLanguageAndTheme() throws Exception {
        UpdatePreferencesRequest expected = new UpdatePreferencesRequest(null, null, PriceColor.RED_UP);
        given(profileService.updatePreferences(ALICE, expected))
                .willReturn(new PreferencesResponse(null, null, PriceColor.RED_UP));

        mockMvc.perform(put("/api/me/preferences")
                        .with(alice())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"language": null, "priceColor": "RED_UP"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.priceColor").value("RED_UP"));
    }

    @Test
    void unknownEnumValueIsBadRequestProblem() throws Exception {
        mockMvc.perform(put("/api/me/preferences")
                        .with(alice())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"language": "fr-FR", "theme": "DARK", "priceColor": "RED_UP"}
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(PROBLEM))
                .andExpect(jsonPath("$.code").value("BAD_REQUEST"))
                .andExpect(jsonPath("$.traceId").exists());
        verifyNoInteractions(profileService);
    }

    @Test
    void enumNamesInsteadOfLanguageTagsAreRejected() throws Exception {
        mockMvc.perform(put("/api/me/preferences")
                        .with(alice())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"language": "EN_US", "priceColor": "RED_UP"}
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("BAD_REQUEST"));
    }

    @Test
    void missingPriceColorIsValidationProblem() throws Exception {
        mockMvc.perform(put("/api/me/preferences")
                        .with(alice())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"language": "zh-CN", "theme": "LIGHT"}
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(PROBLEM))
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.errors[0].field").value("priceColor"))
                .andExpect(jsonPath("$.errors[0].code").value("NotNull"));
        verifyNoInteractions(profileService);
    }

    @Test
    void updatePreferencesWithoutTokenIsUnauthorized() throws Exception {
        mockMvc.perform(put("/api/me/preferences")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"priceColor\": \"RED_UP\"}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
        verifyNoInteractions(profileService);
    }

    @Test
    void userIdComesFromTheTokenNotFromTheRequest() throws Exception {
        given(profileService.updatePreferences(eq(ALICE), any()))
                .willReturn(new PreferencesResponse(null, null, PriceColor.RED_UP));

        // An extra userId field is ignored; the service is called for the token's subject.
        mockMvc.perform(put("/api/me/preferences")
                        .with(alice())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"userId": "someone-else", "priceColor": "RED_UP"}
                                """))
                .andExpect(status().isOk());
    }
}
