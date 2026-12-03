package com.game.lottery.controller;

import com.game.lottery.config.WebPagingConfig;
import com.game.lottery.dto.redemption.CreateRedemptionRequest;
import com.game.lottery.dto.redemption.RedemptionDto;
import com.game.lottery.dto.redemption.RedemptionEligibilityDto;
import com.game.lottery.dto.redemption.RedemptionOptionDto;
import com.game.lottery.enums.RedemptionBlockReason;
import com.game.lottery.enums.RedemptionStatus;
import com.game.lottery.exception.IdempotencyKeyReusedException;
import com.game.lottery.exception.IdempotencyRequestInProgressException;
import com.game.lottery.exception.InsufficientPointsException;
import com.game.lottery.exception.InvalidRedemptionStateException;
import com.game.lottery.exception.RedemptionLimitExceededException;
import com.game.lottery.exception.RedemptionNotEligibleException;
import com.game.lottery.exception.RedemptionNotFoundException;
import com.game.lottery.service.UserProvisioningService;
import com.game.lottery.service.idempotency.IdempotencyService.IdempotentResponse;
import com.game.lottery.service.redemption.RedemptionEligibilityService;
import com.game.lottery.service.redemption.RedemptionOptionService;
import com.game.lottery.service.redemption.RedemptionService;
import com.game.lottery.support.ControllerSliceTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Request/response contract of the user redemption endpoints (spec 9.2); services mocked. */
@ControllerSliceTest(RedemptionController.class)
@Import(WebPagingConfig.class)
class RedemptionControllerTest {

    private static final String KEY = "3f2c9d0e-1b2a-4c5d-8e9f-0a1b2c3d4e5f";

    @Autowired
    private MockMvc mockMvc;
    @MockBean
    private RedemptionService redemptionService;
    @MockBean
    private RedemptionOptionService optionService;
    @MockBean
    private RedemptionEligibilityService eligibilityService;
    @MockBean
    private UserProvisioningService userProvisioningService;

    private final UUID userId = UUID.randomUUID();
    private final UUID optionId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        given(userProvisioningService.ensureUserExists(any(Jwt.class))).willReturn(userId);
    }

    @Test
    void options_shouldReturnActiveOptions() throws Exception {
        given(optionService.listActive()).willReturn(List.of(new RedemptionOptionDto(optionId, "GIFT_CARD_UAH_500",
                "500 UAH", null, 13_000, new BigDecimal("500.00"), "UAH", null)));

        mockMvc.perform(get("/api/v1/redemption-options").with(jwt()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].code").value("GIFT_CARD_UAH_500"))
                .andExpect(jsonPath("$[0].pointsCost").value(13_000))
                .andExpect(jsonPath("$[0].faceValue").value(500.00))
                .andExpect(jsonPath("$[0].description").doesNotExist());
    }

    @Test
    void endpoints_shouldReturn401_withoutToken() throws Exception {
        mockMvc.perform(get("/api/v1/redemption-options")).andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/v1/redemptions/eligibility")).andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/v1/redemptions").header("X-Idempotency-Key", KEY)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"optionId\":\"" + optionId + "\"}"))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(redemptionService, optionService, eligibilityService);
    }

    @Test
    void eligibility_shouldReturnReasonsOfCurrentUser() throws Exception {
        given(eligibilityService.getEligibility(userId)).willReturn(new RedemptionEligibilityDto(false,
                List.of(RedemptionBlockReason.PHONE_NOT_VERIFIED, RedemptionBlockReason.ACCOUNT_TOO_NEW),
                Instant.parse("2027-01-16T10:00:00Z"), 50_000, 100_000, 5_000));

        mockMvc.perform(get("/api/v1/redemptions/eligibility").with(jwt()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.eligible").value(false))
                .andExpect(jsonPath("$.reasons[0]").value("PHONE_NOT_VERIFIED"))
                .andExpect(jsonPath("$.reasons[1]").value("ACCOUNT_TOO_NEW"))
                .andExpect(jsonPath("$.eligibleFrom").value("2027-01-16T10:00:00Z"))
                .andExpect(jsonPath("$.remainingDailyPoints").value(50_000))
                .andExpect(jsonPath("$.minRedemptionPoints").value(5_000));
    }

    @Test
    void create_shouldReturn201WithLocation_andPassKeyAndJwt() throws Exception {
        RedemptionDto dto = redemption(RedemptionStatus.PENDING);
        given(redemptionService.create(eq(userId), any(Jwt.class), eq(new CreateRedemptionRequest(optionId)),
                eq(KEY))).willReturn(new IdempotentResponse<>(201, dto, "/api/v1/redemptions/" + dto.id(), false));

        mockMvc.perform(create(KEY))
                .andExpect(status().isCreated())
                .andExpect(header().string("Location", "/api/v1/redemptions/" + dto.id()))
                .andExpect(header().doesNotExist("X-Idempotent-Replayed"))
                .andExpect(jsonPath("$.id").value(dto.id().toString()))
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.voucherCode").doesNotExist())
                .andExpect(jsonPath("$.createdAt").value("2026-12-02T20:11:38Z"));
    }

    @Test
    void create_shouldSetReplayHeader_whenResponseIsReplayed() throws Exception {
        RedemptionDto dto = redemption(RedemptionStatus.PENDING);
        given(redemptionService.create(eq(userId), any(Jwt.class), any(), eq(KEY)))
                .willReturn(new IdempotentResponse<>(201, dto, "/api/v1/redemptions/" + dto.id(), true));

        mockMvc.perform(create(KEY))
                .andExpect(status().isCreated())
                .andExpect(header().string("X-Idempotent-Replayed", "true"))
                .andExpect(header().string("Location", "/api/v1/redemptions/" + dto.id()));
    }

    @Test
    void create_shouldReturn400ValidationFailed_whenOptionIdMissingOrMalformed() throws Exception {
        mockMvc.perform(post("/api/v1/redemptions").with(jwt()).header("X-Idempotency-Key", KEY)
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("VALIDATION_FAILED"));
        mockMvc.perform(post("/api/v1/redemptions").with(jwt()).header("X-Idempotency-Key", KEY)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"optionId\":\"nope\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("INVALID_PARAMETER"));
        verifyNoInteractions(redemptionService);
    }

    @Test
    void create_shouldMapDomainErrors() throws Exception {
        given(redemptionService.create(eq(userId), any(Jwt.class), any(), eq(KEY)))
                .willThrow(new InsufficientPointsException("Not enough available points"))
                .willThrow(new RedemptionNotEligibleException("too new", Instant.parse("2027-01-16T10:00:00Z")))
                .willThrow(new RedemptionLimitExceededException("pending"))
                .willThrow(new IdempotencyKeyReusedException("reused"))
                .willThrow(new IdempotencyRequestInProgressException("in progress"));

        mockMvc.perform(create(KEY)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("INSUFFICIENT_POINTS"));
        mockMvc.perform(create(KEY)).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("REDEMPTION_NOT_ELIGIBLE"));
        mockMvc.perform(create(KEY)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("REDEMPTION_LIMIT_EXCEEDED"));
        mockMvc.perform(create(KEY)).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.error").value("IDEMPOTENCY_KEY_REUSED"));
        mockMvc.perform(create(KEY)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("IDEMPOTENCY_IN_PROGRESS"));
    }

    @Test
    void list_shouldReturnPage_andRejectUnknownSort() throws Exception {
        given(redemptionService.list(eq(userId), any(Pageable.class)))
                .willReturn(new PageImpl<>(List.of(redemption(RedemptionStatus.APPROVED))));

        mockMvc.perform(get("/api/v1/redemptions").param("sort", "createdAt,asc").with(jwt()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].status").value("APPROVED"))
                .andExpect(jsonPath("$.page.totalElements").value(1));
        mockMvc.perform(get("/api/v1/redemptions").param("sort", "pointsCost,asc").with(jwt()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("INVALID_PARAMETER"));
    }

    @Test
    void list_shouldClampPageSizeTo100() throws Exception {
        given(redemptionService.list(eq(userId), any(Pageable.class))).willReturn(new PageImpl<>(List.of()));

        mockMvc.perform(get("/api/v1/redemptions").param("size", "500").with(jwt())).andExpect(status().isOk());

        ArgumentCaptor<Pageable> pageable = ArgumentCaptor.forClass(Pageable.class);
        verify(redemptionService).list(eq(userId), pageable.capture());
        assertThat(pageable.getValue().getPageSize()).isEqualTo(100);
    }

    @Test
    void cancel_shouldReturnCancelledRedemption_andMapErrors() throws Exception {
        UUID id = UUID.randomUUID();
        UUID missing = UUID.randomUUID();
        UUID decided = UUID.randomUUID();
        given(redemptionService.cancel(userId, id)).willReturn(redemption(RedemptionStatus.CANCELLED));
        given(redemptionService.cancel(userId, missing)).willThrow(new RedemptionNotFoundException("missing"));
        given(redemptionService.cancel(userId, decided)).willThrow(new InvalidRedemptionStateException("decided"));

        mockMvc.perform(post("/api/v1/redemptions/{id}/cancel", id).with(jwt()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELLED"));
        mockMvc.perform(post("/api/v1/redemptions/{id}/cancel", missing).with(jwt()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("REDEMPTION_NOT_FOUND"));
        mockMvc.perform(post("/api/v1/redemptions/{id}/cancel", decided).with(jwt()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("INVALID_REDEMPTION_STATE"));
        mockMvc.perform(post("/api/v1/redemptions/not-a-uuid/cancel").with(jwt()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("INVALID_PARAMETER"));
    }

    private org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder create(String key) {
        return post("/api/v1/redemptions").with(jwt()).header("X-Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content("{\"optionId\":\"" + optionId + "\"}");
    }

    private RedemptionDto redemption(RedemptionStatus status) {
        return new RedemptionDto(UUID.randomUUID(), optionId, "GIFT_CARD_UAH_500", "500 UAH", 13_000,
                new BigDecimal("500.00"), "UAH", status, null, null, null, Instant.parse("2026-12-02T20:11:38Z"),
                null);
    }
}
