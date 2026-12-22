package com.game.lottery.controller;

import com.game.lottery.config.WebPagingConfig;
import com.game.lottery.dto.admin.AdminConversionDto;
import com.game.lottery.dto.admin.PostbackEventDto;
import com.game.lottery.dto.admin.ReviewConversionRequest;
import com.game.lottery.enums.ConversionReviewAction;
import com.game.lottery.enums.ConversionStatus;
import com.game.lottery.enums.PostbackEventKind;
import com.game.lottery.enums.PostbackProcessingStatus;
import com.game.lottery.exception.InvalidConversionStateException;
import com.game.lottery.service.UserProvisioningService;
import com.game.lottery.service.conversion.ConversionQueryService;
import com.game.lottery.service.conversion.ConversionReviewService;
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

@ControllerSliceTest(AdminConversionController.class)
@Import(WebPagingConfig.class)
class AdminConversionControllerTest {

    private static final String CONVERSIONS = "/api/v1/admin/conversions";
    private static final String POSTBACKS = "/api/v1/admin/postbacks";

    @Autowired
    private MockMvc mockMvc;
    @MockBean
    private ConversionQueryService conversionQueryService;
    @MockBean
    private ConversionReviewService conversionReviewService;
    @MockBean
    private UserProvisioningService userProvisioningService;

    private final UUID adminId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        given(userProvisioningService.ensureUserExists(any(Jwt.class))).willReturn(adminId);
    }

    @Test
    void conversions_shouldReturn401_whenNoToken() throws Exception {
        mockMvc.perform(get(CONVERSIONS)).andExpect(status().isUnauthorized());
    }

    @Test
    void conversions_shouldReturn403_whenNotAdmin() throws Exception {
        mockMvc.perform(get(CONVERSIONS).with(jwt().authorities(new SimpleGrantedAuthority("ROLE_USER"))))
                .andExpect(status().isForbidden());
        verifyNoInteractions(conversionQueryService);
    }

    @Test
    void conversions_shouldReturnPageAndPassFilters_whenAdmin() throws Exception {
        UUID userId = UUID.randomUUID();
        AdminConversionDto dto = conversion(UUID.randomUUID(), ConversionStatus.UNDER_REVIEW);
        given(conversionQueryService.searchForAdmin(isNull(), eq(userId), isNull(), eq(true), any(Pageable.class)))
                .willReturn(new PageImpl<>(List.of(dto)));

        mockMvc.perform(get(CONVERSIONS).param("needsReview", "true").param("userId", userId.toString())
                        .with(admin()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].status").value("UNDER_REVIEW"))
                .andExpect(jsonPath("$.content[0].payoutAmount").value(1.0))
                .andExpect(jsonPath("$.content[0].marginApplied").value(0.3))
                .andExpect(jsonPath("$.content[0].reviewReason").value("network quarantined"))
                .andExpect(jsonPath("$.page.totalElements").value(1));
    }

    @Test
    void conversions_shouldReturn400_whenSortNotWhitelistedOrFilterMalformed() throws Exception {
        mockMvc.perform(get(CONVERSIONS).param("sort", "rewardPoints,desc").with(admin()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("INVALID_PARAMETER"));
        mockMvc.perform(get(CONVERSIONS).param("status", "NOPE").with(admin()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("INVALID_PARAMETER"));
        mockMvc.perform(get(CONVERSIONS).param("userId", "not-a-uuid").with(admin()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("INVALID_PARAMETER"));
        verifyNoInteractions(conversionQueryService);
    }

    @Test
    void review_shouldReturnUpdatedConversion_whenAdmin() throws Exception {
        UUID id = UUID.randomUUID();
        given(conversionReviewService.review(eq(id),
                eq(new ReviewConversionRequest(ConversionReviewAction.CREDIT, "verified with provider"))))
                .willReturn(conversion(id, ConversionStatus.PENDING));

        mockMvc.perform(put(CONVERSIONS + "/{id}/review", id).with(admin()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"action\":\"CREDIT\",\"note\":\"verified with provider\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(id.toString()))
                .andExpect(jsonPath("$.status").value("PENDING"));
    }

    @Test
    void review_shouldReturn400ValidationFailed_whenNoteMissingOrActionUnknown() throws Exception {
        UUID id = UUID.randomUUID();
        mockMvc.perform(put(CONVERSIONS + "/{id}/review", id).with(admin()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"action\":\"CREDIT\",\"note\":\" \"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("VALIDATION_FAILED"));
        mockMvc.perform(put(CONVERSIONS + "/{id}/review", id).with(admin()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"action\":\"CREDIT\",\"note\":\"" + "x".repeat(501) + "\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("VALIDATION_FAILED"));
        mockMvc.perform(put(CONVERSIONS + "/{id}/review", id).with(admin()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"action\":\"PAY_OUT\",\"note\":\"x\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("INVALID_PARAMETER"));
        verifyNoInteractions(conversionReviewService);
    }

    @Test
    void review_shouldReturn400InvalidParameter_whenIdIsNotUuid() throws Exception {
        mockMvc.perform(put(CONVERSIONS + "/abc/review").with(admin()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"action\":\"CREDIT\",\"note\":\"x\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("INVALID_PARAMETER"));
    }

    @Test
    void review_shouldReturn409_whenStateDoesNotAllowAction() throws Exception {
        UUID id = UUID.randomUUID();
        given(conversionReviewService.review(eq(id), any()))
                .willThrow(new InvalidConversionStateException("not allowed"));

        mockMvc.perform(put(CONVERSIONS + "/{id}/review", id).with(admin()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"action\":\"DISMISS\",\"note\":\"x\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("INVALID_CONVERSION_STATE"));
    }

    @Test
    void review_shouldReturn403_whenNotAdmin() throws Exception {
        mockMvc.perform(put(CONVERSIONS + "/{id}/review", UUID.randomUUID())
                        .with(jwt().authorities(new SimpleGrantedAuthority("ROLE_USER")))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"action\":\"CREDIT\",\"note\":\"x\"}"))
                .andExpect(status().isForbidden());
        verifyNoInteractions(conversionReviewService);
    }

    @Test
    void postbacks_shouldReturnPageAndPassFilters_whenAdmin() throws Exception {
        PostbackEventDto row = new PostbackEventDto(UUID.randomUUID(), "bitlabs",
                Instant.parse("2026-12-02T20:11:38Z"), "18.199.243.90", "GET", "tx=abc&hash=***", false, true, true,
                PostbackEventKind.CREDIT, "CREDIT:abc", "abc", PostbackProcessingStatus.APPLIED, null, null,
                Instant.parse("2026-12-02T20:11:39Z"));
        given(conversionQueryService.searchPostbacks(eq(PostbackProcessingStatus.APPLIED), eq("bitlabs"),
                any(Pageable.class))).willReturn(new PageImpl<>(List.of(row)));

        mockMvc.perform(get(POSTBACKS).param("status", "APPLIED").param("networkCode", "bitlabs").with(admin()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].networkCode").value("bitlabs"))
                .andExpect(jsonPath("$.content[0].remoteIp").value("18.199.243.90"))
                .andExpect(jsonPath("$.content[0].eventKind").value("CREDIT"))
                .andExpect(jsonPath("$.content[0].processingStatus").value("APPLIED"))
                .andExpect(jsonPath("$.content[0].userAgent").doesNotExist());
    }

    @Test
    void postbacks_shouldReturn400_whenSortNotWhitelisted() throws Exception {
        mockMvc.perform(get(POSTBACKS).param("sort", "createdAt,desc").with(admin()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("INVALID_PARAMETER"));
        verifyNoInteractions(conversionQueryService);
    }

    @Test
    void postbacks_shouldReturn401And403_withoutAdminRole() throws Exception {
        mockMvc.perform(get(POSTBACKS)).andExpect(status().isUnauthorized());
        mockMvc.perform(get(POSTBACKS).with(jwt().authorities(new SimpleGrantedAuthority("ROLE_USER"))))
                .andExpect(status().isForbidden());
    }

    private static AdminConversionDto conversion(UUID id, ConversionStatus status) {
        return new AdminConversionDto(id, "bitlabs", UUID.randomUUID(), null, null, "tx-1", null,
                new BigDecimal("1.0000"), "USD", new BigDecimal("0.3000"), 700, 0, BigDecimal.ZERO, null, null, status, 0,
                Instant.parse("2027-01-01T12:00:00Z"), false, "network quarantined", 0,
                Instant.parse("2026-12-01T12:00:00Z"), null, null, null, 0, 0);
    }

    private static RequestPostProcessor admin() {
        return jwt().authorities(new SimpleGrantedAuthority("ROLE_ADMIN"));
    }
}
