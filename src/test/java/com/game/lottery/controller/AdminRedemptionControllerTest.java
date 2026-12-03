package com.game.lottery.controller;

import com.game.lottery.config.WebPagingConfig;
import com.game.lottery.dto.admin.AdminRedemptionDto;
import com.game.lottery.dto.admin.AdminUserStatsDto;
import com.game.lottery.dto.admin.ApproveRedemptionRequest;
import com.game.lottery.dto.admin.RejectRedemptionRequest;
import com.game.lottery.enums.RedemptionStatus;
import com.game.lottery.exception.InvalidRedemptionStateException;
import com.game.lottery.exception.InvalidRequestException;
import com.game.lottery.exception.RedemptionNotFoundException;
import com.game.lottery.exception.SelfActionForbiddenException;
import com.game.lottery.exception.UserNotEligibleException;
import com.game.lottery.service.UserProvisioningService;
import com.game.lottery.service.redemption.RedemptionAdminService;
import com.game.lottery.support.ControllerSliceTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ControllerSliceTest(AdminRedemptionController.class)
@Import(WebPagingConfig.class)
class AdminRedemptionControllerTest {

    private static final String BASE = "/api/v1/admin/redemptions";

    @Autowired
    private MockMvc mockMvc;
    @MockBean
    private RedemptionAdminService redemptionAdminService;
    @MockBean
    private UserProvisioningService userProvisioningService;

    private final UUID adminId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        given(userProvisioningService.ensureUserExists(any(Jwt.class))).willReturn(adminId);
    }

    @Test
    void list_shouldReturn401And403_withoutAdminRole() throws Exception {
        mockMvc.perform(get(BASE)).andExpect(status().isUnauthorized());
        mockMvc.perform(get(BASE).with(user())).andExpect(status().isForbidden());
        mockMvc.perform(get(BASE + "/{id}", UUID.randomUUID()).with(user())).andExpect(status().isForbidden());
        mockMvc.perform(put(BASE + "/{id}/approve", UUID.randomUUID()).with(user())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"voucherCode\":\"ABCD-1234\"}"))
                .andExpect(status().isForbidden());
        mockMvc.perform(put(BASE + "/{id}/reject", UUID.randomUUID()).with(user())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"no\"}"))
                .andExpect(status().isForbidden());
        verifyNoInteractions(redemptionAdminService);
    }

    @Test
    void list_shouldReturnMaskedPageWithUserContext_whenAdmin() throws Exception {
        AdminRedemptionDto dto = redemption(UUID.randomUUID(), RedemptionStatus.APPROVED, "****1234");
        given(redemptionAdminService.list(eq(RedemptionStatus.APPROVED), any(Pageable.class)))
                .willReturn(new PageImpl<>(List.of(dto)));

        mockMvc.perform(get(BASE).param("status", "APPROVED").param("sort", "createdAt,desc").with(admin()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].status").value("APPROVED"))
                .andExpect(jsonPath("$.content[0].voucherCode").value("****1234"))
                .andExpect(jsonPath("$.content[0].userEmail").value("user@example.com"))
                .andExpect(jsonPath("$.content[0].phoneVerified").value(true))
                .andExpect(jsonPath("$.content[0].userStats.availablePoints").value(14_000))
                .andExpect(jsonPath("$.content[0].userStats.pointsReleasedLast7Days").value(7_000))
                .andExpect(jsonPath("$.page.totalElements").value(1));
    }

    @Test
    void list_shouldPassNullStatus_whenNoFilter() throws Exception {
        given(redemptionAdminService.list(isNull(), any(Pageable.class))).willReturn(new PageImpl<>(List.of()));

        mockMvc.perform(get(BASE).with(admin()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.page.totalElements").value(0));
    }

    @Test
    void list_shouldReturn400_whenSortNotWhitelistedOrStatusUnknown() throws Exception {
        mockMvc.perform(get(BASE).param("sort", "pointsCost,desc").with(admin()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("INVALID_PARAMETER"));
        mockMvc.perform(get(BASE).param("status", "PAID").with(admin()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("INVALID_PARAMETER"));
        verifyNoInteractions(redemptionAdminService);
    }

    @Test
    void get_shouldReturnFullVoucher_andMap404() throws Exception {
        UUID id = UUID.randomUUID();
        given(redemptionAdminService.get(id)).willReturn(redemption(id, RedemptionStatus.APPROVED, "ABCD-1234"));
        UUID missing = UUID.randomUUID();
        given(redemptionAdminService.get(missing)).willThrow(new RedemptionNotFoundException("not found"));

        mockMvc.perform(get(BASE + "/{id}", id).with(admin()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(id.toString()))
                .andExpect(jsonPath("$.voucherCode").value("ABCD-1234"));
        mockMvc.perform(get(BASE + "/{id}", missing).with(admin()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("REDEMPTION_NOT_FOUND"));
        mockMvc.perform(get(BASE + "/not-a-uuid").with(admin()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("INVALID_PARAMETER"));
    }

    @Test
    void approve_shouldReturnDecidedRedemption_whenAdmin() throws Exception {
        UUID id = UUID.randomUUID();
        given(redemptionAdminService.approve(eq(id),
                eq(new ApproveRedemptionRequest("ABCD-1234", null, "sent by email"))))
                .willReturn(redemption(id, RedemptionStatus.APPROVED, "****1234"));

        mockMvc.perform(put(BASE + "/{id}/approve", id).with(admin()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"voucherCode\":\"ABCD-1234\",\"adminNote\":\"sent by email\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("APPROVED"))
                .andExpect(jsonPath("$.voucherCode").value("****1234"));
    }

    @Test
    void approve_shouldReturn400_whenFieldsTooLongOrIdMalformed() throws Exception {
        UUID id = UUID.randomUUID();
        mockMvc.perform(put(BASE + "/{id}/approve", id).with(admin()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"voucherCode\":\"" + "x".repeat(513) + "\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("VALIDATION_FAILED"));
        mockMvc.perform(put(BASE + "/{id}/approve", id).with(admin()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"fulfillmentReference\":\"" + "x".repeat(256) + "\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("VALIDATION_FAILED"));
        mockMvc.perform(put(BASE + "/{id}/approve", id).with(admin()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"voucherCode\":\"A\",\"adminNote\":\"" + "x".repeat(1001) + "\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("VALIDATION_FAILED"));
        mockMvc.perform(put(BASE + "/abc/approve").with(admin()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"voucherCode\":\"A\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("INVALID_PARAMETER"));
        verifyNoInteractions(redemptionAdminService);
    }

    @Test
    void approve_shouldMapDomainErrors() throws Exception {
        UUID id = UUID.randomUUID();
        given(redemptionAdminService.approve(eq(id), any()))
                .willThrow(new InvalidRequestException("voucherCode or fulfillmentReference is required"))
                .willThrow(new SelfActionForbiddenException("Admins cannot decide their own redemptions"))
                .willThrow(new InvalidRedemptionStateException("Only a pending redemption can be decided"))
                .willThrow(new UserNotEligibleException("The user's phone number is not verified"))
                .willThrow(new RedemptionNotFoundException("Redemption not found"));

        approve(id).andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").value("VALIDATION_FAILED"));
        approve(id).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("SELF_ACTION_FORBIDDEN"));
        approve(id).andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("INVALID_REDEMPTION_STATE"));
        approve(id).andExpect(status().isConflict()).andExpect(jsonPath("$.error").value("USER_NOT_ELIGIBLE"));
        approve(id).andExpect(status().isNotFound()).andExpect(jsonPath("$.error").value("REDEMPTION_NOT_FOUND"));
    }

    @Test
    void reject_shouldReturnDecidedRedemption_whenAdmin() throws Exception {
        UUID id = UUID.randomUUID();
        given(redemptionAdminService.reject(eq(id), eq(new RejectRedemptionRequest("duplicate account"))))
                .willReturn(redemption(id, RedemptionStatus.REJECTED, null));

        mockMvc.perform(put(BASE + "/{id}/reject", id).with(admin()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"duplicate account\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("REJECTED"));
    }

    @Test
    void reject_shouldReturn400_whenReasonBlankOrTooLong_and403_whenSelf() throws Exception {
        UUID id = UUID.randomUUID();
        mockMvc.perform(put(BASE + "/{id}/reject", id).with(admin()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\" \"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("VALIDATION_FAILED"));
        mockMvc.perform(put(BASE + "/{id}/reject", id).with(admin()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"" + "x".repeat(501) + "\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("VALIDATION_FAILED"));
        verifyNoInteractions(redemptionAdminService);

        given(redemptionAdminService.reject(eq(id), any()))
                .willThrow(new SelfActionForbiddenException("Admins cannot decide their own redemptions"));
        mockMvc.perform(put(BASE + "/{id}/reject", id).with(admin()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"no\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("SELF_ACTION_FORBIDDEN"));
    }

    private org.springframework.test.web.servlet.ResultActions approve(UUID id) throws Exception {
        return mockMvc.perform(put(BASE + "/{id}/approve", id).with(admin()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"voucherCode\":\"ABCD-1234\"}"));
    }

    private static AdminRedemptionDto redemption(UUID id, RedemptionStatus status, String voucher) {
        AdminUserStatsDto stats = new AdminUserStatsDto(Instant.parse("2026-10-01T00:00:00Z"), 3, 0, 0, 0, 14_000,
                0, 42_000, 7_000);
        return new AdminRedemptionDto(id, UUID.randomUUID(), "GIFT_CARD_USD_10", "Gift card", 10_000,
                new BigDecimal("10.00"), "USD", status, voucher, null,
                status == RedemptionStatus.REJECTED ? "duplicate account" : null,
                Instant.parse("2026-12-01T12:00:00Z"), status == RedemptionStatus.PENDING ? null
                        : Instant.parse("2026-12-02T12:00:00Z"),
                UUID.randomUUID(), "user@example.com", "+380501234567", true, null, null, stats);
    }

    private static RequestPostProcessor admin() {
        return jwt().authorities(new SimpleGrantedAuthority("ROLE_ADMIN"));
    }

    private static RequestPostProcessor user() {
        return jwt().authorities(new SimpleGrantedAuthority("ROLE_USER"));
    }
}
