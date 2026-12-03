package com.game.lottery.service.conversion;

import com.game.lottery.config.ConversionsProperties;
import com.game.lottery.enums.ConversionEventKind;
import com.game.lottery.enums.ConversionEventSource;
import com.game.lottery.enums.ConversionStatus;
import com.game.lottery.enums.NetworkAdapterType;
import com.game.lottery.enums.NetworkPostbackMode;
import com.game.lottery.model.AdvertiserNetwork;
import com.game.lottery.model.Conversion;
import com.game.lottery.model.ConversionEvent;
import com.game.lottery.model.ConversionStatusHistory;
import com.game.lottery.repository.ConversionEventRepository;
import com.game.lottery.repository.ConversionRepository;
import com.game.lottery.repository.ConversionStatusHistoryRepository;
import com.game.lottery.service.conversion.ConversionStateResolver.Resolution;
import com.game.lottery.service.conversion.ConversionStateResolver.Result;
import com.game.lottery.service.ledger.ConversionLedgerOps;
import com.game.lottery.service.ledger.ConversionLedgerOps.ClawbackResult;
import com.game.lottery.service.ledger.PointsAccountService;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

@ExtendWith(MockitoExtension.class)
class ConversionStateResolverTest {

    private static final String REF = "abc123";
    private static final Instant NOW = Instant.parse("2026-12-02T10:00:00Z");

    @Mock
    private ConversionRepository conversionRepository;
    @Mock
    private ConversionEventRepository eventRepository;
    @Mock
    private ConversionLedgerOps ledgerOps;
    @Mock
    private PointsAccountService pointsAccountService;
    @Mock
    private ConversionStatusHistoryRepository historyRepository;
    @Mock
    private ObjectProvider<MeterRegistry> meterRegistryProvider;

    private final MeterRegistry meterRegistry = new SimpleMeterRegistry();
    private final List<ConversionEvent> events = new ArrayList<>();
    private final UUID txnId = UUID.randomUUID();
    private AdvertiserNetwork network;
    private Conversion conversion;
    private ConversionStateResolver resolver;
    private Instant eventTime = NOW.minus(Duration.ofDays(5));

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        given(meterRegistryProvider.getIfAvailable(any(Supplier.class))).willReturn(meterRegistry);
        network = AdvertiserNetwork.builder().id(UUID.randomUUID()).code("bitlabs")
                .adapterType(NetworkAdapterType.BITLABS).holdDays(30).postbackMode(NetworkPostbackMode.ACTIVE)
                .build();
        conversion = Conversion.builder().id(UUID.randomUUID()).network(network).userId(UUID.randomUUID())
                .externalTxnId(REF).payoutAmount(new BigDecimal("2.0000")).payoutCurrency("USD")
                .marginApplied(new BigDecimal("0.3000")).rewardPoints(1400).status(ConversionStatus.PENDING)
                .holdUntil(NOW.plus(Duration.ofDays(25))).build();
        resolver = new ConversionStateResolver(conversionRepository, eventRepository, ledgerOps,
                pointsAccountService, new ConversionHistoryRecorder(historyRepository), new ConversionsProperties(),
                meterRegistryProvider);
        lenient().when(conversionRepository.findByNetworkIdAndExternalTxnIdForUpdate(network.getId(), REF))
                .thenReturn(Optional.of(conversion));
        lenient().when(eventRepository.findByNetworkIdAndConversionRefOrderByReceivedAtAscIdAsc(network.getId(), REF))
                .thenReturn(events);
        lenient().when(historyRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
    }

    @Test
    void resolve_shouldReturnUnmatched_whenNoConversion() {
        given(conversionRepository.findByNetworkIdAndExternalTxnIdForUpdate(network.getId(), REF))
                .willReturn(Optional.empty());

        assertThat(resolver.resolve(network, REF, NOW, null)).isEqualTo(new Resolution(Result.UNMATCHED, null));
        verifyNoInteractions(ledgerOps, historyRepository);
    }

    @Test
    void resolve_shouldKeepPending_whenOnlyCredit() {
        add(ConversionEventKind.CREDIT, "2.0000");

        assertThat(resolver.resolve(network, REF, NOW, null).result()).isEqualTo(Result.NO_CHANGE);
        assertThat(conversion.getStatus()).isEqualTo(ConversionStatus.PENDING);
        verifyNoInteractions(ledgerOps, historyRepository);
    }

    @Test
    void resolve_shouldReversePendingWithL3_whenCreditThenReversal() {
        add(ConversionEventKind.CREDIT, "2.0000");
        add(ConversionEventKind.REVERSAL, "-2.0000");
        given(ledgerOps.postPendingReversal(conversion, "network reversal", null)).willReturn(Optional.of(txnId));

        Resolution resolution = resolver.resolve(network, REF, NOW, null);

        assertThat(resolution).isEqualTo(new Resolution(Result.REVERSED, conversion.getId()));
        assertThat(conversion.getStatus()).isEqualTo(ConversionStatus.REVERSED);
        assertThat(conversion.getReversedAt()).isEqualTo(NOW);
        assertThat(conversion.getReversalReason()).isEqualTo("network reversal");
        ConversionStatusHistory history = singleHistory();
        assertThat(history.getFromStatus()).isEqualTo(ConversionStatus.PENDING);
        assertThat(history.getToStatus()).isEqualTo(ConversionStatus.REVERSED);
        assertThat(history.getPointsTransactionId()).isEqualTo(txnId);
    }

    @Test
    void resolve_shouldClawBackApprovedWithL4_whenReversed() {
        conversion.setStatus(ConversionStatus.APPROVED);
        add(ConversionEventKind.CREDIT, "2.0000");
        add(ConversionEventKind.REVERSAL, "-2.0000");
        given(ledgerOps.postClawback(conversion, "network reversal", null))
                .willReturn(new ClawbackResult(Optional.of(txnId), 400, 1000));

        assertThat(resolver.resolve(network, REF, NOW, null).result()).isEqualTo(Result.REVERSED);
        assertThat(conversion.getClawbackPoints()).isEqualTo(400);
        assertThat(conversion.getDebtPoints()).isEqualTo(1000);
        assertThat(singleHistory().getFromStatus()).isEqualTo(ConversionStatus.APPROVED);
        verify(ledgerOps, never()).postPendingReversal(any(), anyString(), any());
    }

    @Test
    void resolve_shouldStayReversedWithoutLedger_whenReversalThenCredit() {
        // R,C: the credit path created the conversion REVERSED; a re-run changes nothing
        conversion.setStatus(ConversionStatus.REVERSED);
        add(ConversionEventKind.REVERSAL, "-2.0000");
        add(ConversionEventKind.CREDIT, "2.0000");

        assertThat(resolver.resolve(network, REF, NOW, null).result()).isEqualTo(Result.NO_CHANGE);
        verifyNoInteractions(ledgerOps);
    }

    @Test
    void resolve_shouldStayCredited_whenReinstatementOvertakesItsReversal() {
        add(ConversionEventKind.CREDIT, "2.0000");
        add(ConversionEventKind.REINSTATEMENT, "2.0000");
        add(ConversionEventKind.REVERSAL, "-2.0000");

        assertThat(resolver.resolve(network, REF, NOW, null).result()).isEqualTo(Result.NO_CHANGE);
        assertThat(conversion.getStatus()).isEqualTo(ConversionStatus.PENDING);
        verifyNoInteractions(ledgerOps);
    }

    @Test
    void resolve_shouldReinstateWithL5_whenReversedThenReinstated() {
        conversion.setStatus(ConversionStatus.REVERSED);
        conversion.setReversedAt(NOW.minus(Duration.ofDays(1)));
        conversion.setReversalReason("network reversal");
        conversion.setClawbackPoints(200);
        conversion.setDebtPoints(1200);
        add(ConversionEventKind.CREDIT, "2.0000");
        add(ConversionEventKind.REVERSAL, "-2.0000");
        add(ConversionEventKind.REINSTATEMENT, "2.0000");
        given(ledgerOps.postReinstateCredit(conversion, "network reinstatement", null)).willReturn(Optional.of(txnId));

        assertThat(resolver.resolve(network, REF, NOW, null).result()).isEqualTo(Result.REINSTATED);
        assertThat(conversion.getStatus()).isEqualTo(ConversionStatus.PENDING);
        assertThat(conversion.getCycle()).isEqualTo(1);
        assertThat(conversion.getHoldUntil()).isEqualTo(NOW.plus(Duration.ofDays(30)));
        assertThat(conversion.getReversedAt()).isNull();
        assertThat(conversion.getReversalReason()).isNull();
        assertThat(conversion.getClawbackPoints()).isZero();
        assertThat(conversion.getDebtPoints()).isZero();
        verify(pointsAccountService).ensureUserAccounts(conversion.getUserId());
        ConversionStatusHistory history = singleHistory();
        assertThat(history.getFromStatus()).isEqualTo(ConversionStatus.REVERSED);
        assertThat(history.getCycle()).isEqualTo(1);
        assertThat(history.getPointsTransactionId()).isEqualTo(txnId);
    }

    @Test
    void resolve_shouldReverseAgain_whenCreditReversalReinstatementReversal() {
        conversion.setCycle(1);
        add(ConversionEventKind.CREDIT, "2.0000");
        add(ConversionEventKind.REVERSAL, "-2.0000");
        add(ConversionEventKind.REINSTATEMENT, "2.0000");
        add(ConversionEventKind.REVERSAL, "-2.0000");

        assertThat(resolver.resolve(network, REF, NOW, null).result()).isEqualTo(Result.REVERSED);
        verify(ledgerOps).postPendingReversal(conversion, "network reversal", null);
    }

    @Test
    void resolve_shouldFlagForReviewWithoutLedger_whenAmountMismatch() {
        add(ConversionEventKind.CREDIT, "2.0000");
        UUID trigger = add(ConversionEventKind.REVERSAL, "-1.0000");

        Resolution resolution = resolver.resolve(network, REF, NOW, null, null, trigger);

        assertThat(resolution.result()).isEqualTo(Result.NEEDS_REVIEW);
        assertThat(conversion.isReviewRequired()).isTrue();
        assertThat(conversion.getReviewReason()).isEqualTo("reconciliation amount mismatch");
        assertThat(conversion.getStatus()).isEqualTo(ConversionStatus.PENDING);
        assertThat(meterRegistry.counter(ConversionStateResolver.REVIEW_FLAGGED_METRIC).count()).isEqualTo(1);
        ConversionStatusHistory history = singleHistory();
        assertThat(history.isReviewRequired()).isTrue();
        assertThat(history.getConversionEventId()).isEqualTo(trigger);
        verifyNoInteractions(ledgerOps);
    }

    @Test
    void resolve_shouldStayFrozen_whenAlreadyFlagged() {
        conversion.setReviewRequired(true);
        add(ConversionEventKind.CREDIT, "2.0000");
        add(ConversionEventKind.REVERSAL, "-2.0000");

        assertThat(resolver.resolve(network, REF, NOW, null).result()).isEqualTo(Result.NO_CHANGE);
        verifyNoInteractions(ledgerOps, historyRepository);
    }

    @Test
    void resolve_shouldIgnoreMismatch_whenReceivedBeforeReviewDismissed() {
        add(ConversionEventKind.CREDIT, "2.0000");
        add(ConversionEventKind.REVERSAL, "-1.0000");
        conversion.setReviewDismissedAt(eventTime.plusSeconds(60));

        assertThat(resolver.resolve(network, REF, NOW, null).result()).isEqualTo(Result.NO_CHANGE);
        assertThat(conversion.isReviewRequired()).isFalse();
        verifyNoInteractions(ledgerOps);
    }

    @Test
    void resolve_shouldApplyReversal_whenNetworkQuarantined() {
        network.setPostbackMode(NetworkPostbackMode.QUARANTINE);
        add(ConversionEventKind.CREDIT, "2.0000");
        add(ConversionEventKind.REVERSAL, "-2.0000");

        assertThat(resolver.resolve(network, REF, NOW, null).result()).isEqualTo(Result.REVERSED);
        verify(ledgerOps).postPendingReversal(conversion, "network reversal", null);
    }

    @Test
    void resolve_shouldHoldReinstatementForReview_whenNetworkQuarantined() {
        network.setPostbackMode(NetworkPostbackMode.QUARANTINE);
        conversion.setStatus(ConversionStatus.REVERSED);
        add(ConversionEventKind.CREDIT, "2.0000");
        add(ConversionEventKind.REVERSAL, "-2.0000");
        add(ConversionEventKind.REINSTATEMENT, null);

        assertThat(resolver.resolve(network, REF, NOW, null).result()).isEqualTo(Result.REINSTATED_FOR_REVIEW);
        assertThat(conversion.getStatus()).isEqualTo(ConversionStatus.UNDER_REVIEW);
        assertThat(conversion.getCycle()).isEqualTo(1);
        assertThat(conversion.getReviewReason()).isEqualTo("reinstatement while quarantined");
        assertThat(singleHistory().getToStatus()).isEqualTo(ConversionStatus.UNDER_REVIEW);
        verifyNoInteractions(ledgerOps);
    }

    @Test
    void resolve_shouldNotChange_whenUnderReviewOrRejected() {
        add(ConversionEventKind.CREDIT, "2.0000");
        add(ConversionEventKind.REVERSAL, "-2.0000");
        conversion.setStatus(ConversionStatus.UNDER_REVIEW);
        assertThat(resolver.resolve(network, REF, NOW, null).result()).isEqualTo(Result.NO_CHANGE);
        conversion.setStatus(ConversionStatus.REJECTED);
        assertThat(resolver.resolve(network, REF, NOW, null).result()).isEqualTo(Result.NO_CHANGE);
        verifyNoInteractions(ledgerOps, historyRepository);
    }

    @Test
    void resolve_shouldTreatAdminEventsAsMatching_whenAmountDiffers() {
        add(ConversionEventKind.CREDIT, "2.0000");
        events.add(ConversionEvent.builder().id(UUID.randomUUID()).networkId(network.getId())
                .providerEventKey("ADMIN:" + UUID.randomUUID()).conversionRef(REF).kind(ConversionEventKind.REVERSAL)
                .source(ConversionEventSource.ADMIN).signedAmount(new BigDecimal("-0.5000"))
                .receivedAt(nextTime()).build());
        UUID admin = UUID.randomUUID();

        assertThat(resolver.resolve(network, REF, NOW, admin, "fraud", null).result()).isEqualTo(Result.REVERSED);
        assertThat(conversion.getReversalReason()).isEqualTo("fraud");
        verify(ledgerOps).postPendingReversal(eq(conversion), eq("fraud"), eq(admin));
        assertThat(singleHistory().getActorId()).isEqualTo(admin);
    }

    @Test
    void matching_shouldAcceptWithinTolerance_andAbsentAmounts() {
        BigDecimal payout = new BigDecimal("2.0000");
        assertThat(ConversionStateResolver.matching(event(ConversionEventKind.REVERSAL, "-2.0001"), payout)).isTrue();
        assertThat(ConversionStateResolver.matching(event(ConversionEventKind.REVERSAL, "-2.0002"), payout)).isFalse();
        assertThat(ConversionStateResolver.matching(event(ConversionEventKind.REVERSAL, null), payout)).isTrue();
        assertThat(ConversionStateResolver.matching(event(ConversionEventKind.CREDIT, "9"), payout)).isTrue();
    }

    private UUID add(ConversionEventKind kind, String amount) {
        ConversionEvent event = event(kind, amount);
        events.add(event);
        return event.getId();
    }

    private ConversionEvent event(ConversionEventKind kind, String amount) {
        return ConversionEvent.builder().id(UUID.randomUUID()).networkId(network.getId())
                .providerEventKey(kind + ":" + UUID.randomUUID()).conversionRef(REF).kind(kind)
                .source(ConversionEventSource.POSTBACK).signedAmount(amount == null ? null : new BigDecimal(amount))
                .receivedAt(nextTime()).build();
    }

    private Instant nextTime() {
        eventTime = eventTime.plusSeconds(1);
        return eventTime;
    }

    private ConversionStatusHistory singleHistory() {
        ArgumentCaptor<ConversionStatusHistory> captor = ArgumentCaptor.forClass(ConversionStatusHistory.class);
        verify(historyRepository).save(captor.capture());
        ConversionStatusHistory history = captor.getValue();
        assertThat(history.getConversionId()).isEqualTo(conversion.getId());
        assertThat(history.getToStatus()).isEqualTo(conversion.getStatus());
        assertThat(history.getCreatedAt()).isEqualTo(NOW);
        return history;
    }
}
