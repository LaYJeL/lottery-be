package com.game.lottery.controller;

import com.game.lottery.enums.AccountStatus;
import com.game.lottery.model.User;
import com.game.lottery.model.UserOnboarding;
import com.game.lottery.model.UserProfile;
import com.game.lottery.repository.UserRepository;
import com.game.lottery.service.UserManagementService;
import com.game.lottery.service.UserProvisioningService;
import com.game.lottery.support.ControllerSliceTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.test.web.servlet.MockMvc;

import java.util.Optional;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.BDDMockito.given;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ControllerSliceTest(UserController.class)
public class UserControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private UserRepository userRepository;

    @MockBean
    private UserProvisioningService userProvisioningService;

    @MockBean
    private UserManagementService userManagementService;

    @Test
    void getMe_shouldReturnUserProfile() throws Exception {
        UUID userId = UUID.randomUUID();
        // UserProvisioningFilter resolves the current user from the JWT via the provisioning service
        given(userProvisioningService.ensureUserExists(any(Jwt.class))).willReturn(userId);

        User user = User.builder()
                .id(userId)
                .accountStatus(AccountStatus.ACTIVE)
                .build();

        UserProfile profile = UserProfile.empty(user);
        profile.setEmail("test@example.com");
        profile.setFirstName("John");
        profile.setLastName("Doe");
        profile.setDisplayName("John Doe");
        user.setProfile(profile);

        // The controller reads the onboarding checklist
        UserOnboarding checklist = UserOnboarding.empty(user);
        user.setChecklist(checklist);

        given(userRepository.findWithProfileAndChecklistById(userId)).willReturn(Optional.of(user));

        mockMvc.perform(get("/api/v1/users/me")
                .with(jwt().jwt(j -> j.subject(userId.toString())))
                .contentType(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(userId.toString()))
                .andExpect(jsonPath("$.email").value("test@example.com"))
                .andExpect(jsonPath("$.firstName").value("John"));
    }

    @Test
    void getMe_shouldReturn401_whenNoToken() throws Exception {
        mockMvc.perform(get("/api/v1/users/me"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void updateProfile_shouldReturn400_whenCountryIsNotAlpha2Code() throws Exception {
        UUID userId = UUID.randomUUID();
        given(userProvisioningService.ensureUserExists(any(Jwt.class))).willReturn(userId);

        mockMvc.perform(put("/api/v1/users/me")
                        .with(jwt().jwt(j -> j.subject(userId.toString())))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"country\":\"Ukraine\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("VALIDATION_FAILED"));
        verify(userProvisioningService, never()).updateProfile(any(), any(), any());
    }

    @Test
    void updateProfile_shouldAcceptAlpha2CodeOrBlank_whenCountryGiven() throws Exception {
        UUID userId = UUID.randomUUID();
        given(userProvisioningService.ensureUserExists(any(Jwt.class))).willReturn(userId);

        for (String body : new String[] {"{\"country\":\"UA\"}", "{\"country\":\"\"}", "{}"}) {
            mockMvc.perform(put("/api/v1/users/me")
                            .with(jwt().jwt(j -> j.subject(userId.toString())))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(body))
                    .andExpect(status().isOk());
        }
        verify(userProvisioningService, times(3)).updateProfile(eq(userId), any(), any(Jwt.class));
    }
}
