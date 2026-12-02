package com.game.lottery.controller;

import com.game.lottery.dto.admin.AdminPhoneVerificationDto;
import com.game.lottery.exception.PhoneAlreadyInUseException;
import com.game.lottery.exception.SelfActionForbiddenException;
import com.game.lottery.exception.UserNotFoundException;
import com.game.lottery.service.UserProvisioningService;
import com.game.lottery.service.phone.PhoneVerificationBindingService;
import com.game.lottery.support.ControllerSliceTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ControllerSliceTest(AdminUserController.class)
class AdminUserControllerTest {

    private static final String BODY = "{\"verified\":true,\"reason\":\"called the number\"}";

    @Autowired
    private MockMvc mockMvc;
    @MockBean
    private PhoneVerificationBindingService phoneVerificationBindingService;
    @MockBean
    private UserProvisioningService userProvisioningService;

    private final UUID adminId = UUID.randomUUID();
    private final UUID userId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        given(userProvisioningService.ensureUserExists(any(Jwt.class))).willReturn(adminId);
    }

    @Test
    void override_shouldReturn401_whenNoToken() throws Exception {
        mockMvc.perform(put(url(userId)).contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void override_shouldReturn403_whenNotAdmin() throws Exception {
        mockMvc.perform(put(url(userId)).contentType(MediaType.APPLICATION_JSON).content(BODY)
                        .with(jwt().authorities(new SimpleGrantedAuthority("ROLE_USER"))))
                .andExpect(status().isForbidden());
        verifyNoInteractions(phoneVerificationBindingService);
    }

    @Test
    void override_shouldReturnDto_whenAdmin() throws Exception {
        given(phoneVerificationBindingService.overrideByAdmin(userId, true, "called the number"))
                .willReturn(new AdminPhoneVerificationDto(userId, "+380*****67", true));

        mockMvc.perform(put(url(userId)).contentType(MediaType.APPLICATION_JSON).content(BODY).with(admin()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.userId").value(userId.toString()))
                .andExpect(jsonPath("$.phone").value("+380*****67"))
                .andExpect(jsonPath("$.phoneVerified").value(true));
    }

    @Test
    void override_shouldReturn400_whenReasonMissing() throws Exception {
        mockMvc.perform(put(url(userId)).contentType(MediaType.APPLICATION_JSON).content("{\"verified\":true}")
                        .with(admin()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("VALIDATION_FAILED"));
        verifyNoInteractions(phoneVerificationBindingService);
    }

    @Test
    void override_shouldReturn400_whenReasonTooLongOrVerifiedMissing() throws Exception {
        String longReason = "x".repeat(501);
        mockMvc.perform(put(url(userId)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"verified\":true,\"reason\":\"" + longReason + "\"}").with(admin()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("VALIDATION_FAILED"));
        mockMvc.perform(put(url(userId)).contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"r\"}")
                        .with(admin()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("VALIDATION_FAILED"));
        verifyNoInteractions(phoneVerificationBindingService);
    }

    @Test
    void override_shouldReturn400InvalidParameter_whenUserIdIsNotUuid() throws Exception {
        mockMvc.perform(put("/api/v1/admin/users/not-a-uuid/phone-verification")
                        .contentType(MediaType.APPLICATION_JSON).content(BODY).with(admin()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("INVALID_PARAMETER"));
    }

    @Test
    void override_shouldMapServiceErrors_whenOverrideRejected() throws Exception {
        given(phoneVerificationBindingService.overrideByAdmin(userId, true, "called the number"))
                .willThrow(new SelfActionForbiddenException("self"))
                .willThrow(new PhoneAlreadyInUseException("taken"))
                .willThrow(new UserNotFoundException("missing"));

        mockMvc.perform(put(url(userId)).contentType(MediaType.APPLICATION_JSON).content(BODY).with(admin()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("SELF_ACTION_FORBIDDEN"));
        mockMvc.perform(put(url(userId)).contentType(MediaType.APPLICATION_JSON).content(BODY).with(admin()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("PHONE_ALREADY_IN_USE"));
        mockMvc.perform(put(url(userId)).contentType(MediaType.APPLICATION_JSON).content(BODY).with(admin()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("USER_NOT_FOUND"));
    }

    private static String url(UUID id) {
        return "/api/v1/admin/users/" + id + "/phone-verification";
    }

    private static RequestPostProcessor admin() {
        return jwt().authorities(new SimpleGrantedAuthority("ROLE_ADMIN"));
    }
}
