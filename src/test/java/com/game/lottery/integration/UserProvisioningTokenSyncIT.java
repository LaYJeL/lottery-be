package com.game.lottery.integration;

import com.game.lottery.config.CacheConfig;
import com.game.lottery.service.UserProvisioningService;
import com.game.lottery.support.IntegrationTestBase;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cache.CacheManager;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.JwtRequestPostProcessor;

import java.util.Objects;
import java.util.UUID;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Every {@code users_by_sub} cache miss (10 minutes) syncs the stored user with the token claims. The access token
 * keeps the claims it was issued with (and a profile edit in the app never changes the names in Keycloak), so the
 * sync must not undo what the user changed in the app: {@code PUT /api/v1/users/me} and the local e-mail update.
 */
class UserProvisioningTokenSyncIT extends IntegrationTestBase {

    @Autowired
    private UserProvisioningService userProvisioningService;
    @Autowired
    private CacheManager cacheManager;

    @Test
    void ensureUserExists_shouldKeepProfileAndEmailEditedInTheApp_whenCacheMissSyncsAnOlderToken() throws Exception {
        UUID userId = UUID.randomUUID();

        // First request provisions the user from the token
        mockMvc.perform(get("/api/v1/users/me").with(token(userId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.firstName").value("Kc"))
                .andExpect(jsonPath("$.email").value(userId + "@example.com"))
                .andExpect(jsonPath("$.onboardingStatus.emailVerified").value(true));

        // The user edits the profile and changes the e-mail address in the app
        mockMvc.perform(put("/api/v1/users/me").with(token(userId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"firstName\":\"Local\",\"lastName\":\"Edited\"}"))
                .andExpect(status().isOk());
        userProvisioningService.updateEmailLocal(userId, "changed-" + userId + "@example.com");

        // Cache entry expires; the next request still carries the token with the old claims
        Objects.requireNonNull(cacheManager.getCache(CacheConfig.USERS_BY_SUB_CACHE)).evict(userId.toString());

        mockMvc.perform(get("/api/v1/users/me").with(token(userId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.firstName").value("Local"))
                .andExpect(jsonPath("$.lastName").value("Edited"))
                .andExpect(jsonPath("$.email").value("changed-" + userId + "@example.com"))
                .andExpect(jsonPath("$.onboardingStatus.emailVerified").value(false));
    }

    /** Token as Keycloak issued it at login: names and a verified e-mail address. */
    private JwtRequestPostProcessor token(UUID userId) {
        return jwt().jwt(j -> j.subject(userId.toString())
                        .claim("auth_time", clock.instant().getEpochSecond())
                        .claim("email", userId + "@example.com")
                        .claim("email_verified", true)
                        .claim("given_name", "Kc")
                        .claim("family_name", "Name"))
                .authorities(new SimpleGrantedAuthority("ROLE_USER"));
    }
}
