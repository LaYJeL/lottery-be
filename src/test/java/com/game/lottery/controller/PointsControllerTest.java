package com.game.lottery.controller;

import com.game.lottery.config.WebPagingConfig;
import com.game.lottery.dto.points.ConversionDto;
import com.game.lottery.dto.points.LedgerEntryDto;
import com.game.lottery.dto.points.PointsBalanceDto;
import com.game.lottery.enums.ConversionStatus;
import com.game.lottery.enums.LedgerReferenceType;
import com.game.lottery.enums.PointsTransactionType;
import com.game.lottery.service.UserProvisioningService;
import com.game.lottery.service.conversion.ConversionQueryService;
import com.game.lottery.service.ledger.PointsQueryService;
import com.game.lottery.support.ControllerSliceTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.test.web.servlet.MockMvc;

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
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ControllerSliceTest(PointsController.class)
@Import(WebPagingConfig.class)
class PointsControllerTest {

    @Autowired
    private MockMvc mockMvc;
    @MockBean
    private PointsQueryService pointsQueryService;
    @MockBean
    private ConversionQueryService conversionQueryService;
    @MockBean
    private UserProvisioningService userProvisioningService;

    private final UUID userId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        given(userProvisioningService.ensureUserExists(any(Jwt.class))).willReturn(userId);
        given(pointsQueryService.getLedger(eq(userId), any(Pageable.class))).willReturn(new PageImpl<>(List.of()));
    }

    @Test
    void balance_shouldReturn401_whenNoToken() throws Exception {
        mockMvc.perform(get("/api/v1/points/balance")).andExpect(status().isUnauthorized());
    }

    @Test
    void balance_shouldReturnBalancesOfCurrentUser_whenAuthenticated() throws Exception {
        given(pointsQueryService.getBalance(userId)).willReturn(new PointsBalanceDto(700, 1200, 300, 50, 5000));

        mockMvc.perform(get("/api/v1/points/balance").with(jwt()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.pending").value(700))
                .andExpect(jsonPath("$.available").value(1200))
                .andExpect(jsonPath("$.reserved").value(300))
                .andExpect(jsonPath("$.debt").value(50))
                .andExpect(jsonPath("$.minRedemptionPoints").value(5000));
    }

    @Test
    void ledger_shouldReturnEntriesOfCurrentUser_whenAuthenticated() throws Exception {
        UUID txn = UUID.randomUUID();
        UUID conversion = UUID.randomUUID();
        LedgerEntryDto entry = new LedgerEntryDto(UUID.randomUUID(), txn, PointsTransactionType.CONVERSION_PENDING_CREDIT,
                "PENDING", 700, 700L, LedgerReferenceType.CONVERSION, conversion, "Offer reward",
                Instant.parse("2026-06-01T12:00:00Z"));
        given(pointsQueryService.getLedger(eq(userId), any(Pageable.class))).willReturn(new PageImpl<>(List.of(entry)));

        mockMvc.perform(get("/api/v1/points/ledger").with(jwt()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].transactionId").value(txn.toString()))
                .andExpect(jsonPath("$.content[0].transactionType").value("CONVERSION_PENDING_CREDIT"))
                .andExpect(jsonPath("$.content[0].accountType").value("PENDING"))
                .andExpect(jsonPath("$.content[0].amount").value(700))
                .andExpect(jsonPath("$.content[0].referenceType").value("CONVERSION"))
                .andExpect(jsonPath("$.content[0].referenceId").value(conversion.toString()));
    }

    @Test
    void ledger_shouldReturn400InvalidParameter_whenSortPropertyNotWhitelisted() throws Exception {
        mockMvc.perform(get("/api/v1/points/ledger").param("sort", "amount,desc").with(jwt()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("INVALID_PARAMETER"));
        verifyNoInteractions(pointsQueryService);
    }

    @Test
    void ledger_shouldAcceptWhitelistedSort_whenCreatedAt() throws Exception {
        mockMvc.perform(get("/api/v1/points/ledger").param("sort", "createdAt,asc").with(jwt()))
                .andExpect(status().isOk());
    }

    @Test
    void ledger_shouldClampPageSizeTo100_whenClientAsksForMore() throws Exception {
        mockMvc.perform(get("/api/v1/points/ledger").param("size", "500").with(jwt()))
                .andExpect(status().isOk());

        ArgumentCaptor<Pageable> pageable = ArgumentCaptor.forClass(Pageable.class);
        verify(pointsQueryService).getLedger(eq(userId), pageable.capture());
        assertThat(pageable.getValue().getPageSize()).isEqualTo(100);
    }

    @Test
    void ledger_shouldDefaultToPageSize20_whenNoPagingGiven() throws Exception {
        mockMvc.perform(get("/api/v1/points/ledger").with(jwt())).andExpect(status().isOk());

        ArgumentCaptor<Pageable> pageable = ArgumentCaptor.forClass(Pageable.class);
        verify(pointsQueryService).getLedger(eq(userId), pageable.capture());
        assertThat(pageable.getValue().getPageSize()).isEqualTo(20);
        assertThat(pageable.getValue().getPageNumber()).isZero();
    }

    @Test
    void conversions_shouldReturnConversionsOfCurrentUser_whenAuthenticated() throws Exception {
        UUID id = UUID.randomUUID();
        ConversionDto dto = new ConversionDto(id, "bitlabs", "BitLabs", null, 700, 20, ConversionStatus.PENDING, true,
                Instant.parse("2027-01-01T12:00:00Z"), Instant.parse("2026-12-01T12:00:00Z"), null, null);
        given(conversionQueryService.getUserConversions(eq(userId), any(Pageable.class)))
                .willReturn(new PageImpl<>(List.of(dto)));

        mockMvc.perform(get("/api/v1/points/conversions").param("sort", "createdAt,asc").with(jwt()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].id").value(id.toString()))
                .andExpect(jsonPath("$.content[0].networkCode").value("bitlabs"))
                .andExpect(jsonPath("$.content[0].networkName").value("BitLabs"))
                .andExpect(jsonPath("$.content[0].offerTitle").doesNotExist())
                .andExpect(jsonPath("$.content[0].rewardPoints").value(700))
                .andExpect(jsonPath("$.content[0].bonusPoints").value(20))
                .andExpect(jsonPath("$.content[0].status").value("PENDING"))
                .andExpect(jsonPath("$.content[0].underReview").value(true))
                .andExpect(jsonPath("$.content[0].holdUntil").value("2027-01-01T12:00:00Z"))
                .andExpect(jsonPath("$.content[0].payoutAmount").doesNotExist());
    }

    @Test
    void conversions_shouldReturn400InvalidParameter_whenSortPropertyNotWhitelisted() throws Exception {
        mockMvc.perform(get("/api/v1/points/conversions").param("sort", "rewardPoints,desc").with(jwt()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("INVALID_PARAMETER"));
        verifyNoInteractions(conversionQueryService);
    }

    @Test
    void conversions_shouldReturn401_whenNoToken() throws Exception {
        mockMvc.perform(get("/api/v1/points/conversions")).andExpect(status().isUnauthorized());
    }
}
