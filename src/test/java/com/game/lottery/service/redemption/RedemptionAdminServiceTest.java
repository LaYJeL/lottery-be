package com.game.lottery.service.redemption;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.game.lottery.config.RedemptionProperties;
import com.game.lottery.dto.admin.AdminRedemptionDto;
import com.game.lottery.dto.admin.AdminUserStatsDto;
import com.game.lottery.dto.admin.ApproveRedemptionRequest;
import com.game.lottery.dto.admin.RejectRedemptionRequest;
import com.game.lottery.enums.AccountStatus;
import com.game.lottery.enums.AdminAuditAction;
import com.game.lottery.enums.RedemptionStatus;
import com.game.lottery.exception.InvalidRedemptionStateException;
import com.game.lottery.exception.InvalidRequestException;
import com.game.lottery.exception.RedemptionNotFoundException;
import com.game.lottery.exception.SelfActionForbiddenException;
import com.game.lottery.exception.UserHasDebtException;
import com.game.lottery.exception.UserNotEligibleException;
import com.game.lottery.mapper.RedemptionMapperImpl;
import com.game.lottery.model.RedemptionOption;
import com.game.lottery.model.RedemptionRequest;
import com.game.lottery.persistence.LockTimeouts;
import com.game.lottery.repository.RedemptionRequestRepository;
import com.game.lottery.security.CurrentUser;
import com.game.lottery.service.audit.AdminAuditService;
import com.game.lottery.service.ledger.RedemptionLedgerOps;
import com.game.lottery.service.redemption.AdminUserStatsQuery.UserContext;
import com.game.lottery.service.redemption.RedemptionAdminService.RedemptionAuditSnapshot;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

@ExtendWith(MockitoExtension.class)
class RedemptionAdminServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-02T10:00:00Z");
    private static final String VOUCHER = "GIFT-ABCD-9876";

    @Mock
    private RedemptionRequestRepository redemptionRepository;
    @Mock
    private RedemptionLedgerOps ledgerOps;
    @Mock
    private AdminUserStatsQuery userStatsQuery;
    @Mock
    private AdminAuditService adminAuditService;
    @Mock
    private LockTimeouts lockTimeouts;

    private final RedemptionProperties properties = new RedemptionProperties();
    private final UUID adminId = UUID.randomUUID();
    private final UUID userId = UUID.randomUUID();
    private RedemptionAdminService service;
    private RedemptionRequest redemption;
    private ListAppender<ILoggingEvent> logs;

    @BeforeEach
    void setUp() {
        service = new RedemptionAdminService(redemptionRepository, ledgerOps, userStatsQuery, adminAuditService,
                lockTimeouts, new RedemptionMapperImpl(), properties, Clock.fixed(NOW, ZoneOffset.UTC));
        RedemptionOption option = RedemptionOption.builder().id(UUID.randomUUID()).code("GIFT_CARD_UAH_500")
                .title("500 UAH card").pointsCost(13_000).faceValue(new BigDecimal("500.00")).faceCurrency("UAH")
                .active(true).build();
        redemption = RedemptionRequest.builder().id(UUID.randomUUID()).userId(userId).option(option)
                .pointsCost(13_000).faceValue(new BigDecimal("500.00")).faceCurrency("UAH")
                .status(RedemptionStatus.PENDING).build();
        lenient().when(redemptionRepository.findByIdForUpdate(redemption.getId())).thenReturn(Optional.of(redemption));
        givenUser(AccountStatus.ACTIVE, true);
        CurrentUser.set(adminId);
        logs = new ListAppender<>();
        logs.start();
        ((Logger) LoggerFactory.getLogger(RedemptionAdminService.class)).addAppender(logs);
    }

    @AfterEach
    void tearDown() {
        CurrentUser.clear();
        ((Logger) LoggerFactory.getLogger(RedemptionAdminService.class)).detachAppender(logs);
    }

    @Test
    void approve_shouldFulfilAndAuditWithoutVoucherCode_whenPendingAndUserEligible() throws Exception {
        UUID settleTxn = UUID.randomUUID();
        given(ledgerOps.fulfill(redemption, RedemptionAdminService.FULFILL_DESCRIPTION, adminId))
                .willReturn(settleTxn);

        AdminRedemptionDto dto = service.approve(redemption.getId(),
                new ApproveRedemptionRequest("  " + VOUCHER + " ", null, "sent by e-mail"));

        assertThat(redemption.getStatus()).isEqualTo(RedemptionStatus.APPROVED);
        assertThat(redemption.getVoucherCode()).isEqualTo(VOUCHER);
        assertThat(redemption.getSettleTxnId()).isEqualTo(settleTxn);
        assertThat(redemption.getDecidedBy()).isEqualTo(adminId);
        assertThat(redemption.getDecidedAt()).isEqualTo(NOW);
        assertThat(redemption.getAdminNote()).isEqualTo("sent by e-mail");
        assertThat(dto.voucherCode()).isEqualTo("****9876");
        assertThat(dto.status()).isEqualTo(RedemptionStatus.APPROVED);
        InOrder order = inOrder(lockTimeouts, redemptionRepository, ledgerOps);
        order.verify(lockTimeouts).apply();
        order.verify(redemptionRepository).findByIdForUpdate(redemption.getId());
        order.verify(ledgerOps).fulfill(redemption, RedemptionAdminService.FULFILL_DESCRIPTION, adminId);

        ArgumentCaptor<Object> after = ArgumentCaptor.forClass(Object.class);
        verify(adminAuditService).record(eq(AdminAuditAction.REDEMPTION_APPROVE), eq("REDEMPTION"),
                eq(redemption.getId()), any(RedemptionAuditSnapshot.class), after.capture(), isNull());
        RedemptionAuditSnapshot snapshot = (RedemptionAuditSnapshot) after.getValue();
        assertThat(snapshot.adminNote()).isEqualTo("sent by e-mail");
        assertThat(snapshot.voucherCodeSet()).isTrue();
        String auditJson = new ObjectMapper().registerModule(new JavaTimeModule()).writeValueAsString(snapshot);
        assertThat(auditJson).doesNotContain(VOUCHER);
        assertThat(logs.list).extracting(ILoggingEvent::getFormattedMessage)
                .isNotEmpty()
                .noneMatch(line -> line.contains(VOUCHER));
    }

    @Test
    void approve_shouldRequireVoucherCodeOrReference_beforeLocking() {
        assertThatThrownBy(() -> service.approve(redemption.getId(), new ApproveRedemptionRequest(" ", "", "x")))
                .isInstanceOf(InvalidRequestException.class);
        verifyNoInteractions(lockTimeouts, ledgerOps);
        verify(redemptionRepository, never()).findByIdForUpdate(any());
    }

    @Test
    void approve_shouldAcceptFulfilmentReferenceAlone() {
        AdminRedemptionDto dto = service.approve(redemption.getId(),
                new ApproveRedemptionRequest(null, "order-42", null));

        assertThat(dto.fulfillmentReference()).isEqualTo("order-42");
        assertThat(dto.voucherCode()).isNull();
    }

    @Test
    void approveAndReject_shouldThrow403_whenAdminOwnsTheRedemption() {
        CurrentUser.set(userId);

        assertThatThrownBy(() -> service.approve(redemption.getId(), new ApproveRedemptionRequest(VOUCHER, null, null)))
                .isInstanceOf(SelfActionForbiddenException.class);
        assertThatThrownBy(() -> service.reject(redemption.getId(), new RejectRedemptionRequest("no")))
                .isInstanceOf(SelfActionForbiddenException.class);
        verifyNoInteractions(ledgerOps, adminAuditService);
        assertThat(redemption.getStatus()).isEqualTo(RedemptionStatus.PENDING);
    }

    @Test
    void approve_shouldThrow409UserNotEligible_whenUserBlockedOrPhoneUnverified() {
        givenUser(AccountStatus.BLOCKED, true);
        assertThatThrownBy(() -> service.approve(redemption.getId(), new ApproveRedemptionRequest(VOUCHER, null, null)))
                .isInstanceOf(UserNotEligibleException.class).hasMessageContaining("BLOCKED");

        givenUser(AccountStatus.ACTIVE, false);
        assertThatThrownBy(() -> service.approve(redemption.getId(), new ApproveRedemptionRequest(VOUCHER, null, null)))
                .isInstanceOf(UserNotEligibleException.class).hasMessageContaining("phone");
        verifyNoInteractions(ledgerOps);
    }

    @Test
    void approve_shouldPropagateUserHasDebt_fromTheLedgerBuilder() {
        given(ledgerOps.fulfill(redemption, RedemptionAdminService.FULFILL_DESCRIPTION, adminId))
                .willThrow(new UserHasDebtException("The user owes points; reject the redemption instead"));

        assertThatThrownBy(() -> service.approve(redemption.getId(), new ApproveRedemptionRequest(VOUCHER, null, null)))
                .isInstanceOf(UserHasDebtException.class);
        assertThat(redemption.getStatus()).isEqualTo(RedemptionStatus.PENDING);
        verifyNoInteractions(adminAuditService);
    }

    @Test
    void approveAndReject_shouldThrow409_whenNotPending() {
        redemption.setStatus(RedemptionStatus.CANCELLED);

        assertThatThrownBy(() -> service.approve(redemption.getId(), new ApproveRedemptionRequest(VOUCHER, null, null)))
                .isInstanceOf(InvalidRedemptionStateException.class);
        assertThatThrownBy(() -> service.reject(redemption.getId(), new RejectRedemptionRequest("no")))
                .isInstanceOf(InvalidRedemptionStateException.class);
        verifyNoInteractions(ledgerOps);
    }

    @Test
    void approve_shouldThrow404_whenRedemptionMissing() {
        UUID missing = UUID.randomUUID();
        given(redemptionRepository.findByIdForUpdate(missing)).willReturn(Optional.empty());

        assertThatThrownBy(() -> service.approve(missing, new ApproveRedemptionRequest(VOUCHER, null, null)))
                .isInstanceOf(RedemptionNotFoundException.class);
    }

    @Test
    void reject_shouldReleasePointsAndStoreReason() {
        AdminRedemptionDto dto = service.reject(redemption.getId(), new RejectRedemptionRequest(" out of stock "));

        verify(ledgerOps).release(redemption, RedemptionAdminService.REJECT_DESCRIPTION, adminId);
        assertThat(redemption.getStatus()).isEqualTo(RedemptionStatus.REJECTED);
        assertThat(redemption.getRejectionReason()).isEqualTo("out of stock");
        assertThat(redemption.getDecidedBy()).isEqualTo(adminId);
        assertThat(dto.rejectionReason()).isEqualTo("out of stock");
        verify(adminAuditService).record(eq(AdminAuditAction.REDEMPTION_REJECT), eq("REDEMPTION"),
                eq(redemption.getId()), any(), any(), eq("out of stock"));
    }

    @Test
    void get_shouldShowFullVoucherAndAuditVoucherView_onlyWhenCodePresent() {
        redemption.setStatus(RedemptionStatus.APPROVED);
        redemption.setVoucherCode(VOUCHER);
        given(redemptionRepository.findWithOptionById(redemption.getId())).willReturn(Optional.of(redemption));

        assertThat(service.get(redemption.getId()).voucherCode()).isEqualTo(VOUCHER);
        verify(adminAuditService).record(AdminAuditAction.VOUCHER_VIEW, "REDEMPTION", redemption.getId(), null, null,
                null);

        redemption.setVoucherCode(null);
        assertThat(service.get(redemption.getId()).voucherCode()).isNull();
        verify(adminAuditService, times(1)).record(any(), any(), any(), any(), any(), any());
    }

    @Test
    void list_shouldMaskVoucherCodes_andLoadUserContextOnceForThePage() {
        redemption.setVoucherCode(VOUCHER);
        RedemptionRequest second = RedemptionRequest.builder().id(UUID.randomUUID()).userId(userId)
                .option(redemption.getOption()).pointsCost(13_000).faceValue(new BigDecimal("500.00"))
                .faceCurrency("UAH").status(RedemptionStatus.PENDING).build();
        given(redemptionRepository.searchForAdmin(eq(RedemptionStatus.APPROVED), any(Pageable.class)))
                .willReturn(new PageImpl<>(List.of(redemption, second)));

        List<AdminRedemptionDto> rows = service.list(RedemptionStatus.APPROVED, PageRequest.of(0, 20)).getContent();

        assertThat(rows).extracting(AdminRedemptionDto::voucherCode).containsExactly("****9876", null);
        assertThat(rows).extracting(AdminRedemptionDto::userEmail).containsOnly("user@example.com");
        ArgumentCaptor<Collection<UUID>> ids = ArgumentCaptor.forClass(Collection.class);
        verify(userStatsQuery, times(1)).load(ids.capture(), eq(NOW));
        assertThat(ids.getValue()).containsExactly(userId);
        ArgumentCaptor<Pageable> pageable = ArgumentCaptor.forClass(Pageable.class);
        verify(redemptionRepository).searchForAdmin(eq(RedemptionStatus.APPROVED), pageable.capture());
        assertThat(pageable.getValue().getSort().getOrderFor("createdAt").isAscending()).isTrue();
        verifyNoInteractions(adminAuditService);
    }

    @Test
    void mask_shouldKeepLastFourCharacters() {
        assertThat(RedemptionAdminService.mask(null)).isNull();
        assertThat(RedemptionAdminService.mask("1234")).isEqualTo("****");
        assertThat(RedemptionAdminService.mask("12345")).isEqualTo("****2345");
    }

    private void givenUser(AccountStatus status, boolean phoneVerified) {
        AdminUserStatsDto stats = new AdminUserStatsDto(NOW.minusSeconds(86_400 * 60L), 3, 0, 0, 0, 13_000, 0, 30_000,
                0);
        lenient().when(userStatsQuery.load(anyCollection(), eq(NOW))).thenReturn(Map.of(userId,
                new UserContext("user@example.com", "+380671234567", phoneVerified, status, stats)));
    }
}
