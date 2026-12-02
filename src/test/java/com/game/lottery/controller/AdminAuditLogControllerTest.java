package com.game.lottery.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.game.lottery.dto.admin.AdminAuditLogDto;
import com.game.lottery.enums.AdminAuditAction;
import com.game.lottery.service.UserProvisioningService;
import com.game.lottery.service.audit.AdminAuditService;
import com.game.lottery.support.ControllerSliceTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ControllerSliceTest(AdminAuditLogController.class)
class AdminAuditLogControllerTest {

    private static final String URL = "/api/v1/admin/audit-log";

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ObjectMapper objectMapper;
    @MockBean
    private AdminAuditService adminAuditService;
    @MockBean
    private UserProvisioningService userProvisioningService;

    private final UUID adminId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        given(userProvisioningService.ensureUserExists(any(Jwt.class))).willReturn(adminId);
    }

    @Test
    void list_shouldReturn401_whenNoToken() throws Exception {
        mockMvc.perform(get(URL)).andExpect(status().isUnauthorized());
    }

    @Test
    void list_shouldReturn403_whenNotAdmin() throws Exception {
        mockMvc.perform(get(URL).with(jwt().authorities(new SimpleGrantedAuthority("ROLE_USER"))))
                .andExpect(status().isForbidden());
        verifyNoInteractions(adminAuditService);
    }

    @Test
    void list_shouldReturnPageAndPassFilters_whenAdmin() throws Exception {
        UUID entityId = UUID.randomUUID();
        AdminAuditLogDto row = new AdminAuditLogDto(UUID.randomUUID(), adminId,
                AdminAuditAction.PHONE_VERIFICATION_OVERRIDE, "USER", entityId,
                objectMapper.readTree("{\"phoneVerified\":false}"), objectMapper.readTree("{\"phoneVerified\":true}"),
                "support ticket", Instant.parse("2026-06-01T12:00:00Z"));
        given(adminAuditService.search(eq("USER"), eq(entityId), any(Pageable.class)))
                .willReturn(new PageImpl<>(List.of(row)));

        mockMvc.perform(get(URL).param("entityType", "USER").param("entityId", entityId.toString())
                        .with(admin()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].action").value("PHONE_VERIFICATION_OVERRIDE"))
                .andExpect(jsonPath("$.content[0].entityId").value(entityId.toString()))
                .andExpect(jsonPath("$.content[0].before.phoneVerified").value(false))
                .andExpect(jsonPath("$.content[0].after.phoneVerified").value(true))
                .andExpect(jsonPath("$.content[0].reason").value("support ticket"));
    }

    @Test
    void list_shouldAllowNoFilters_whenAdmin() throws Exception {
        given(adminAuditService.search(isNull(), isNull(), any(Pageable.class))).willReturn(new PageImpl<>(List.of()));

        mockMvc.perform(get(URL).with(admin())).andExpect(status().isOk());

        verify(adminAuditService).search(isNull(), isNull(), any(Pageable.class));
    }

    @Test
    void list_shouldReturn400InvalidParameter_whenEntityIdIsNotUuid() throws Exception {
        mockMvc.perform(get(URL).param("entityId", "not-a-uuid").with(admin()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("INVALID_PARAMETER"));
        verifyNoInteractions(adminAuditService);
    }

    private static org.springframework.test.web.servlet.request.RequestPostProcessor admin() {
        return jwt().authorities(new SimpleGrantedAuthority("ROLE_ADMIN"));
    }
}
