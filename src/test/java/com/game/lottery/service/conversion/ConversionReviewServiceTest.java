package com.game.lottery.service.conversion;

import com.game.lottery.config.ConversionsProperties;
import com.game.lottery.dto.admin.AdminConversionDto;
import com.game.lottery.dto.admin.ReviewConversionRequest;
import com.game.lottery.enums.AdminAuditAction;
import com.game.lottery.enums.ConversionEventKind;
import com.game.lottery.enums.ConversionEventSource;
import com.game.lottery.enums.ConversionReviewAction;
import com.game.lottery.enums.ConversionStatus;
import com.game.lottery.enums.NetworkAdapterType;
import com.game.lottery.enums.NetworkPostbackMode;
import com.game.lottery.exception.ConversionNotFoundException;
import com.game.lottery.exception.CurrencyNotConfiguredException;
import com.game.lottery.exception.InvalidConversionStateException;
import com.game.lottery.exception.InvalidRequestException;
import com.game.lottery.exception.SelfActionForbiddenException;
import com.game.lottery.mapper.ConversionMapperImpl;
import com.game.lottery.model.AdvertiserNetwork;
import com.game.lottery.model.Conversion;
import com.game.lottery.model.ConversionEvent;
import com.game.lottery.model.ConversionStatusHistory;
import com.game.lottery.model.Offer;
import com.game.lottery.persistence.LockTimeouts;
import com.game.lottery.repository.ConversionEventRepository;
import com.game.lottery.repository.ConversionRepository;
import com.game.lottery.repository.ConversionRepository.ConversionReference;
import com.game.lottery.repository.ConversionStatusHistoryRepository;
import com.game.lottery.security.CurrentUser;
import com.game.lottery.service.audit.AdminAuditService;
import com.game.lottery.service.conversion.ConversionReviewService.ConversionAuditSnapshot;
import com.game.lottery.service.ledger.ConversionLedgerOps;
import com.game.lottery.service.ledger.PointsAccountService;
import com.game.lottery.service.ledger.RewardCalculator;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

@ExtendWith(MockitoExtension.class)
class ConversionReviewServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-02T10:00:00Z");
    private static final String REF = "tx-1";
    private static final String NOTE = "checked with the network";

    @Mock
    private ConversionRepository conversionRepository;
    @Mock
    private ConversionEventRepository eventRepository;
    @Mock
    private ConversionLocks conversionLocks;
    @Mock
    private LockTimeouts lockTimeouts;
    @Mock
    private RewardCalculator rewardCalculator;
    @Mock
    private PointsAccountService pointsAccountService;
    @Mock
    private ConversionLedgerOps ledgerOps;
    @Mock
    private ConversionStatusHistoryRepository historyRepository;
    @Mock
    private ConversionStateResolver stateResolver;
    @Mock
    private AdminAuditService adminAuditService;

    private final UUID adminId = UUID.randomUUID();
    private final UUID txnId = UUID.randomUUID();
    private final List<ConversionEvent> events = new ArrayList<>();
    private AdvertiserNetwork network;
    private Conversion conversion;
    private ConversionReviewService service;

    @BeforeEach
    void setUp() {
        CurrentUser.set(adminId);
        network = AdvertiserNetwork.builder().id(UUID.randomUUID()).code("bitlabs")
                .adapterType(NetworkAdapterType.BITLABS).holdDays(30).postbackMode(NetworkPostbackMode.ACTIVE)
                .build();
        conversion = Conversion.builder().id(UUID.randomUUID()).network(network).userId(UUID.randomUUID())
                .externalTxnId(REF).payoutAmount(new BigDecimal("1.0000")).payoutCurrency("USD")
                .marginApplied(new BigDecimal("0.3000")).rewardPoints(0).status(ConversionStatus.UNDER_REVIEW)
                .reviewReason("network quarantined").holdUntil(NOW.plus(Duration.ofDays(20))).build();
        service = new ConversionReviewService(conversionRepository, eventRepository, conversionLocks, lockTimeouts,
                rewardCalculator, pointsAccountService, ledgerOps, new ConversionHistoryRecorder(historyRepository),
                stateResolver, adminAuditService, new ConversionMapperImpl(), new ConversionsProperties(),
                Clock.fixed(NOW, ZoneOffset.UTC));
        lenient().when(conversionRepository.findReferenceById(conversion.getId()))
                .thenReturn(Optional.of(reference(network.getId(), REF)));
        lenient().when(conversionRepository.findByIdForUpdate(conversion.getId()))
                .thenReturn(Optional.of(conversion));
        lenient().when(eventRepository.findByNetworkIdAndConversionRefOrderByReceivedAtAscIdAsc(network.getId(), REF))
                .thenReturn(events);
        lenient().when(eventRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        lenient().when(historyRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        lenient().when(rewardCalculator.rewardPoints(new BigDecimal("1.0000"), "USD", new BigDecimal("0.3000")))
                .thenReturn(700L);
    }

    @AfterEach
    void tearDown() {
        CurrentUser.clear();
    }

    @Test
    void review_shouldCreditUnderReviewWithL1_whenCycleZero() {
        add(ConversionEventKind.CREDIT, "1.0000");
        given(ledgerOps.postPendingCredit(conversion, "Offer reward", adminId)).willReturn(Optional.of(txnId));

        AdminConversionDto dto = service.review(conversion.getId(), request(ConversionReviewAction.CREDIT));

        assertThat(conversion.getStatus()).isEqualTo(ConversionStatus.PENDING);
        assertThat(conversion.getRewardPoints()).isEqualTo(700);
        assertThat(conversion.getHoldUntil()).isEqualTo(NOW.plus(Duration.ofDays(20)));
        assertThat(conversion.isReviewRequired()).isFalse();
        assertThat(conversion.getReviewReason()).isNull();
        assertThat(dto.status()).isEqualTo(ConversionStatus.PENDING);
        assertThat(dto.networkCode()).isEqualTo("bitlabs");
        verify(pointsAccountService).ensureUserAccounts(conversion.getUserId());
        ConversionStatusHistory history = singleHistory();
        assertThat(history.getFromStatus()).isEqualTo(ConversionStatus.UNDER_REVIEW);
        assertThat(history.getToStatus()).isEqualTo(ConversionStatus.PENDING);
        assertThat(history.getActorId()).isEqualTo(adminId);
        assertThat(history.getPointsTransactionId()).isEqualTo(txnId);
        InOrder order = inOrder(lockTimeouts, conversionLocks, conversionRepository);
        order.verify(lockTimeouts).apply();
        order.verify(conversionLocks).lockReference(network.getId(), REF);
        order.verify(conversionRepository).findByIdForUpdate(conversion.getId());
    }

    @Test
    void review_shouldApplyStoredBonusRateToRecomputedPoints_whenCrediting() {
        conversion.setBonusRate(new BigDecimal("0.0600"));
        add(ConversionEventKind.CREDIT, "1.0000");
        given(ledgerOps.postPendingCredit(conversion, "Offer reward", adminId)).willReturn(Optional.of(txnId));

        AdminConversionDto dto = service.review(conversion.getId(), request(ConversionReviewAction.CREDIT));

        assertThat(conversion.getRewardPoints()).isEqualTo(742);
        assertThat(conversion.getBonusPoints()).isEqualTo(42);
        assertThat(dto.rewardPoints()).isEqualTo(742);
        assertThat(dto.bonusPoints()).isEqualTo(42);
        assertThat(dto.bonusRate()).isEqualByComparingTo("0.06");
    }

    @Test
    void review_shouldCreditWithL5_whenCycleAboveZero() {
        conversion.setCycle(1);
        conversion.setReversedAt(NOW.minus(Duration.ofDays(2)));
        conversion.setReversalReason("network reversal");
        add(ConversionEventKind.CREDIT, "1.0000");
        add(ConversionEventKind.REVERSAL, "-1.0000");
        add(ConversionEventKind.REINSTATEMENT, "1.0000");
        given(ledgerOps.postReinstateCredit(conversion, "Offer reward", adminId)).willReturn(Optional.of(txnId));

        service.review(conversion.getId(), request(ConversionReviewAction.CREDIT));

        assertThat(conversion.getStatus()).isEqualTo(ConversionStatus.PENDING);
        assertThat(conversion.getCycle()).isEqualTo(1);
        assertThat(conversion.getReversedAt()).isNull();
        assertThat(conversion.getReversalReason()).isNull();
        // a fresh hold from the admin decision (network hold 30 d), not the original NOW + 20 d
        assertThat(conversion.getHoldUntil()).isEqualTo(NOW.plus(Duration.ofDays(30)));
        verify(ledgerOps, never()).postPendingCredit(any(), any(), any());
    }

    @Test
    void review_shouldKeepLaterHoldUntil_whenCreditingCycleAboveZeroBeforeTheOriginalHoldEnds() {
        conversion.setCycle(1);
        conversion.setHoldUntil(NOW.plus(Duration.ofDays(45)));
        add(ConversionEventKind.CREDIT, "1.0000");
        add(ConversionEventKind.REVERSAL, "-1.0000");
        add(ConversionEventKind.REINSTATEMENT, "1.0000");
        given(ledgerOps.postReinstateCredit(conversion, "Offer reward", adminId)).willReturn(Optional.of(txnId));

        service.review(conversion.getId(), request(ConversionReviewAction.CREDIT));

        assertThat(conversion.getStatus()).isEqualTo(ConversionStatus.PENDING);
        assertThat(conversion.getHoldUntil()).isEqualTo(NOW.plus(Duration.ofDays(45)));
    }

    @Test
    void review_shouldReverseWithoutLedger_whenCreditHasPriorReversal() {
        add(ConversionEventKind.REVERSAL, "-1.0000");
        add(ConversionEventKind.CREDIT, "1.0000");

        service.review(conversion.getId(), request(ConversionReviewAction.CREDIT));

        assertThat(conversion.getStatus()).isEqualTo(ConversionStatus.REVERSED);
        assertThat(conversion.getReversedAt()).isEqualTo(NOW);
        assertThat(conversion.getReversalReason()).isEqualTo(NOTE);
        assertThat(conversion.isReviewRequired()).isFalse();
        verifyNoInteractions(ledgerOps, pointsAccountService);
        assertThat(singleHistory().getToStatus()).isEqualTo(ConversionStatus.REVERSED);
    }

    @Test
    void review_shouldCreditAndFreeze_whenEventAmountDoesNotMatch() {
        add(ConversionEventKind.CREDIT, "1.0000");
        add(ConversionEventKind.REVERSAL, "-0.5000");
        given(ledgerOps.postPendingCredit(any(), any(), any())).willReturn(Optional.of(txnId));

        service.review(conversion.getId(), request(ConversionReviewAction.CREDIT));

        assertThat(conversion.getStatus()).isEqualTo(ConversionStatus.PENDING);
        assertThat(conversion.isReviewRequired()).isTrue();
        assertThat(conversion.getReviewReason()).isEqualTo("reconciliation amount mismatch");
    }

    @Test
    void review_shouldCapCreditAtOfferReward_whenGenericOffer() {
        conversion.setOffer(Offer.builder().id(UUID.randomUUID()).rewardPoints(500).build());
        add(ConversionEventKind.CREDIT, "1.0000");

        service.review(conversion.getId(), request(ConversionReviewAction.CREDIT));

        assertThat(conversion.getRewardPoints()).isEqualTo(500);
    }

    @Test
    void review_shouldReturn400_whenCurrencyStillNotConfigured() {
        conversion.setPayoutCurrency("GBP");
        given(rewardCalculator.rewardPoints(any(), eq("GBP"), any()))
                .willThrow(new CurrencyNotConfiguredException("GBP"));

        assertThatThrownBy(() -> service.review(conversion.getId(), request(ConversionReviewAction.CREDIT)))
                .isInstanceOf(InvalidRequestException.class);
        assertThat(conversion.getStatus()).isEqualTo(ConversionStatus.UNDER_REVIEW);
        verifyNoInteractions(ledgerOps, adminAuditService);
    }

    @Test
    void review_shouldRejectUnderReview_withoutLedger() {
        service.review(conversion.getId(), request(ConversionReviewAction.REJECT));

        assertThat(conversion.getStatus()).isEqualTo(ConversionStatus.REJECTED);
        verifyNoInteractions(ledgerOps, stateResolver);
        assertThat(singleHistory().getToStatus()).isEqualTo(ConversionStatus.REJECTED);
    }

    @Test
    void review_shouldInsertAdminReversalAndResolve_whenApplyReversalOnFrozenConversion() {
        frozen(ConversionStatus.APPROVED);

        service.review(conversion.getId(), request(ConversionReviewAction.APPLY_REVERSAL));

        ArgumentCaptor<ConversionEvent> event = ArgumentCaptor.forClass(ConversionEvent.class);
        verify(eventRepository).save(event.capture());
        assertThat(event.getValue().getSource()).isEqualTo(ConversionEventSource.ADMIN);
        assertThat(event.getValue().getKind()).isEqualTo(ConversionEventKind.REVERSAL);
        assertThat(event.getValue().getProviderEventKey()).startsWith("ADMIN:");
        assertThat(event.getValue().getSignedAmount()).isEqualByComparingTo("-1.0000");
        assertThat(event.getValue().getCreatedBy()).isEqualTo(adminId);
        assertThat(event.getValue().getConversionRef()).isEqualTo(REF);
        assertThat(conversion.isReviewRequired()).isFalse();
        assertThat(conversion.getReviewDismissedAt()).isEqualTo(NOW);
        verify(stateResolver).resolve(network, REF, NOW, adminId, NOTE, event.getValue().getId());
        assertThat(singleHistory().isReviewRequired()).isFalse();
    }

    @Test
    void review_shouldUnfreezeResetBackoffAndResolve_whenDismiss() {
        frozen(ConversionStatus.PENDING);
        conversion.setReleaseAttempts(5);
        conversion.setNextReleaseAttemptAt(NOW.plus(Duration.ofHours(6)));

        service.review(conversion.getId(), request(ConversionReviewAction.DISMISS));

        assertThat(conversion.isReviewRequired()).isFalse();
        assertThat(conversion.getReviewDismissedAt()).isEqualTo(NOW);
        assertThat(conversion.getReleaseAttempts()).isZero();
        assertThat(conversion.getNextReleaseAttemptAt()).isNull();
        verify(stateResolver).resolve(eq(network), eq(REF), eq(NOW), eq(adminId), isNull(), isNull());
        verify(eventRepository, never()).save(any());
        assertThat(singleHistory().getActorId()).isEqualTo(adminId);
    }

    @ParameterizedTest
    @MethodSource("invalidCombinations")
    void review_shouldReturn409_whenActionNotAllowedInState(ConversionStatus status, boolean reviewRequired,
            ConversionReviewAction action) {
        conversion.setStatus(status);
        conversion.setReviewRequired(reviewRequired);

        assertThatThrownBy(() -> service.review(conversion.getId(), request(action)))
                .isInstanceOf(InvalidConversionStateException.class);
        verifyNoInteractions(ledgerOps, stateResolver, adminAuditService);
    }

    static Stream<Arguments> invalidCombinations() {
        return Stream.of(
                Arguments.of(ConversionStatus.UNDER_REVIEW, false, ConversionReviewAction.APPLY_REVERSAL),
                Arguments.of(ConversionStatus.UNDER_REVIEW, false, ConversionReviewAction.DISMISS),
                Arguments.of(ConversionStatus.PENDING, false, ConversionReviewAction.CREDIT),
                Arguments.of(ConversionStatus.PENDING, false, ConversionReviewAction.APPLY_REVERSAL),
                Arguments.of(ConversionStatus.PENDING, false, ConversionReviewAction.DISMISS),
                Arguments.of(ConversionStatus.PENDING, true, ConversionReviewAction.CREDIT),
                Arguments.of(ConversionStatus.APPROVED, true, ConversionReviewAction.REJECT),
                Arguments.of(ConversionStatus.REVERSED, false, ConversionReviewAction.CREDIT),
                Arguments.of(ConversionStatus.REVERSED, false, ConversionReviewAction.DISMISS),
                Arguments.of(ConversionStatus.REJECTED, false, ConversionReviewAction.CREDIT),
                Arguments.of(ConversionStatus.REJECTED, false, ConversionReviewAction.REJECT));
    }

    @Test
    void review_shouldReturn403_whenAdminReviewsOwnConversion() {
        CurrentUser.set(conversion.getUserId());

        assertThatThrownBy(() -> service.review(conversion.getId(), request(ConversionReviewAction.REJECT)))
                .isInstanceOf(SelfActionForbiddenException.class);
        assertThat(conversion.getStatus()).isEqualTo(ConversionStatus.UNDER_REVIEW);
        verifyNoInteractions(adminAuditService);
    }

    @Test
    void review_shouldReturn404_whenConversionMissing() {
        UUID missing = UUID.randomUUID();
        given(conversionRepository.findReferenceById(missing)).willReturn(Optional.empty());

        assertThatThrownBy(() -> service.review(missing, request(ConversionReviewAction.REJECT)))
                .isInstanceOf(ConversionNotFoundException.class);
    }

    @Test
    void review_shouldWriteAuditRowWithBeforeAfterAndNote() {
        service.review(conversion.getId(), request(ConversionReviewAction.REJECT));

        verify(adminAuditService).record(AdminAuditAction.CONVERSION_REVIEW, "CONVERSION", conversion.getId(),
                new ConversionAuditSnapshot(ConversionStatus.UNDER_REVIEW, false, 0, 0, null),
                new ConversionAuditSnapshot(ConversionStatus.REJECTED, false, 0, 0, ConversionReviewAction.REJECT),
                NOTE);
    }

    private void frozen(ConversionStatus status) {
        conversion.setStatus(status);
        conversion.setRewardPoints(700);
        conversion.setReviewRequired(true);
        conversion.setReviewReason("reconciliation amount mismatch");
    }

    private void add(ConversionEventKind kind, String amount) {
        events.add(ConversionEvent.builder().id(UUID.randomUUID()).networkId(network.getId())
                .providerEventKey(kind + ":" + events.size()).conversionRef(REF).kind(kind)
                .source(ConversionEventSource.POSTBACK).signedAmount(new BigDecimal(amount))
                .receivedAt(NOW.minus(Duration.ofDays(3)).plusSeconds(events.size())).build());
    }

    private ConversionStatusHistory singleHistory() {
        ArgumentCaptor<ConversionStatusHistory> captor = ArgumentCaptor.forClass(ConversionStatusHistory.class);
        verify(historyRepository).save(captor.capture());
        return captor.getValue();
    }

    private static ReviewConversionRequest request(ConversionReviewAction action) {
        return new ReviewConversionRequest(action, NOTE);
    }

    private static ConversionReference reference(UUID networkId, String ref) {
        return new ConversionReference() {
            @Override
            public UUID getNetworkId() {
                return networkId;
            }

            @Override
            public String getExternalTxnId() {
                return ref;
            }
        };
    }
}
