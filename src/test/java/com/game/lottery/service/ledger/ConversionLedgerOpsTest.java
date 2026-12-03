package com.game.lottery.service.ledger;

import com.game.lottery.enums.ConversionStatus;
import com.game.lottery.enums.LedgerReferenceType;
import com.game.lottery.enums.PointsTransactionType;
import com.game.lottery.exception.DuplicateLedgerTransactionException;
import com.game.lottery.exception.LedgerInvariantViolationException;
import com.game.lottery.model.Conversion;
import com.game.lottery.service.ledger.PointsAccountService.UserAccounts;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verifyNoInteractions;

@ExtendWith(MockitoExtension.class)
class ConversionLedgerOpsTest {

    private static final long P = 700;

    @Mock
    private LedgerService ledgerService;
    @Mock
    private ObjectProvider<MeterRegistry> meterRegistryProvider;
    @Captor
    private ArgumentCaptor<PostingSpec> specCaptor;
    @Captor
    private ArgumentCaptor<Function<LockedBalances, List<LedgerLeg>>> builderCaptor;

    private final MeterRegistry meterRegistry = new SimpleMeterRegistry();
    private final UserAccounts ids = LedgerTestData.accounts();
    private final UUID txnId = UUID.randomUUID();
    private ConversionLedgerOps ops;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        given(meterRegistryProvider.getIfAvailable(any(Supplier.class))).willReturn(meterRegistry);
        ops = new ConversionLedgerOps(ledgerService, meterRegistryProvider);
    }

    @Test
    void postPendingCredit_shouldPostIssuanceToPending_whenCycleZero() {
        Conversion conversion = conversion(0, P);
        stubPost();

        assertThat(ops.postPendingCredit(conversion, "offer", null)).contains(txnId);

        PostingSpec spec = specCaptor.getValue();
        assertThat(spec.type()).isEqualTo(PointsTransactionType.CONVERSION_PENDING_CREDIT);
        assertThat(spec.referenceType()).isEqualTo(LedgerReferenceType.CONVERSION);
        assertThat(spec.referenceId()).isEqualTo(conversion.getId());
        assertThat(spec.userId()).isEqualTo(conversion.getUserId());
        assertThat(spec.idempotencyKey()).isEqualTo("conv:" + conversion.getId() + ":c0:credit");
        assertThat(legs(0, 0, 0, 0)).containsExactly(
                new LedgerLeg(SystemAccounts.ISSUANCE_ID, -P), new LedgerLeg(ids.pending(), P));
    }

    @Test
    void postRelease_shouldSettleDebtFirst_whenUserHasDebt() {
        Conversion conversion = conversion(0, P);
        stubPost();

        ops.postRelease(conversion, null, null);

        assertThat(specCaptor.getValue().type()).isEqualTo(PointsTransactionType.CONVERSION_RELEASE);
        assertThat(specCaptor.getValue().idempotencyKey()).isEqualTo("conv:" + conversion.getId() + ":c0:release");
        // D=300, P=700 -> DEBT +300, AVAILABLE +400
        assertThat(legs(P, 0, 0, 300)).containsExactly(new LedgerLeg(ids.pending(), -P),
                new LedgerLeg(ids.debt(), 300), new LedgerLeg(ids.available(), 400));
    }

    @Test
    void postRelease_shouldCreditAvailable_whenNoDebt() {
        stubPost();

        ops.postRelease(conversion(0, P), null, null);

        assertThat(legs(P, 10, 0, 0)).containsExactly(new LedgerLeg(ids.pending(), -P),
                new LedgerLeg(ids.available(), P));
    }

    @Test
    void postPendingReversal_shouldReturnPendingToIssuance() {
        Conversion conversion = conversion(0, P);
        stubPost();

        ops.postPendingReversal(conversion, "network reversal", null);

        assertThat(specCaptor.getValue().type()).isEqualTo(PointsTransactionType.CONVERSION_REVERSAL_PENDING);
        assertThat(specCaptor.getValue().idempotencyKey()).isEqualTo("conv:" + conversion.getId() + ":c0:reversal");
        assertThat(legs(P, 0, 0, 0)).containsExactly(new LedgerLeg(ids.pending(), -P),
                new LedgerLeg(SystemAccounts.ISSUANCE_ID, P));
    }

    @Test
    void postClawback_shouldSplitAvailableAndDebt_whenAvailableTooSmall() {
        Conversion conversion = conversion(0, P);
        given(ledgerService.post(specCaptor.capture(), builderCaptor.capture())).willAnswer(invocation -> {
            Function<LockedBalances, List<LedgerLeg>> builder = invocation.getArgument(1);
            builder.apply(LedgerTestData.balances(ids, 0, 200, 0, 0));
            return Optional.of(txnId);
        });

        ConversionLedgerOps.ClawbackResult result = ops.postClawback(conversion, "network reversal", null);

        assertThat(specCaptor.getValue().type()).isEqualTo(PointsTransactionType.CONVERSION_REVERSAL_CLAWBACK);
        assertThat(result).isEqualTo(new ConversionLedgerOps.ClawbackResult(Optional.of(txnId), 200, 500));
        // AVAILABLE=200, P=700 -> AVAILABLE -200, DEBT -500, ISSUANCE +700
        assertThat(builderCaptor.getValue().apply(LedgerTestData.balances(ids, 0, 200, 0, 0))).containsExactly(
                new LedgerLeg(ids.available(), -200), new LedgerLeg(ids.debt(), -500),
                new LedgerLeg(SystemAccounts.ISSUANCE_ID, P));
        assertThat(meterRegistry.counter(ConversionLedgerOps.DEBT_CREATED_METRIC).count()).isEqualTo(1.0);
    }

    @Test
    void postClawback_shouldNotCountDebt_whenAvailableCoversPoints() {
        given(ledgerService.post(any(), any())).willAnswer(invocation -> {
            Function<LockedBalances, List<LedgerLeg>> builder = invocation.getArgument(1);
            builder.apply(LedgerTestData.balances(ids, 0, 5000, 0, 0));
            return Optional.of(txnId);
        });

        ConversionLedgerOps.ClawbackResult result = ops.postClawback(conversion(0, P), null, null);

        assertThat(result.clawbackPoints()).isEqualTo(P);
        assertThat(result.debtPoints()).isZero();
        assertThat(meterRegistry.counter(ConversionLedgerOps.DEBT_CREATED_METRIC).count()).isZero();
    }

    @Test
    void postClawback_shouldPropagateDuplicate_whenReplayedWithSameKey() {
        Conversion conversion = conversion(0, P);
        given(ledgerService.post(any(), any())).willAnswer(invocation -> {
            Function<LockedBalances, List<LedgerLeg>> builder = invocation.getArgument(1);
            builder.apply(LedgerTestData.balances(ids, 0, 5000, 0, 0));
            return Optional.of(txnId);
        }).willThrow(new DuplicateLedgerTransactionException("Ledger transaction already posted"));

        ops.postClawback(conversion, null, null);

        assertThatThrownBy(() -> ops.postClawback(conversion, null, null))
                .isInstanceOf(DuplicateLedgerTransactionException.class);
    }

    @Test
    void postClawback_shouldThrowInvariantViolation_whenLedgerReturnsWithoutRunningBuilder() {
        given(ledgerService.post(any(), any())).willReturn(Optional.of(txnId));

        assertThatThrownBy(() -> ops.postClawback(conversion(0, P), null, null))
                .isInstanceOf(LedgerInvariantViolationException.class)
                .hasMessageContaining(":reversal");
    }

    @Test
    void postReinstateCredit_shouldUseCurrentCycleKey() {
        Conversion conversion = conversion(1, P);
        stubPost();

        ops.postReinstateCredit(conversion, null, null);

        assertThat(specCaptor.getValue().type()).isEqualTo(PointsTransactionType.CONVERSION_REINSTATE_CREDIT);
        assertThat(specCaptor.getValue().idempotencyKey()).isEqualTo("conv:" + conversion.getId() + ":c1:credit");
        assertThat(legs(0, 0, 0, 0)).containsExactly(
                new LedgerLeg(SystemAccounts.ISSUANCE_ID, -P), new LedgerLeg(ids.pending(), P));
    }

    @Test
    void allOperations_shouldPostNothing_whenRewardPointsZero() {
        Conversion conversion = conversion(0, 0);

        assertThat(ops.postPendingCredit(conversion, null, null)).isEmpty();
        assertThat(ops.postReinstateCredit(conversion, null, null)).isEmpty();
        assertThat(ops.postRelease(conversion, null, null)).isEmpty();
        assertThat(ops.postPendingReversal(conversion, null, null)).isEmpty();
        assertThat(ops.postClawback(conversion, null, null))
                .isEqualTo(new ConversionLedgerOps.ClawbackResult(Optional.empty(), 0, 0));
        verifyNoInteractions(ledgerService);
    }

    private void stubPost() {
        given(ledgerService.post(specCaptor.capture(), builderCaptor.capture())).willReturn(Optional.of(txnId));
    }

    private List<LedgerLeg> legs(long pending, long available, long reserved, long debt) {
        return builderCaptor.getValue().apply(LedgerTestData.balances(ids, pending, available, reserved, debt));
    }

    private static Conversion conversion(int cycle, long points) {
        return Conversion.builder()
                .id(UUID.randomUUID())
                .userId(UUID.randomUUID())
                .cycle(cycle)
                .rewardPoints(points)
                .status(ConversionStatus.PENDING)
                .build();
    }
}
