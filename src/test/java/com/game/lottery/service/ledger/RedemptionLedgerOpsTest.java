package com.game.lottery.service.ledger;

import com.game.lottery.enums.LedgerReferenceType;
import com.game.lottery.enums.PointsTransactionType;
import com.game.lottery.enums.RedemptionStatus;
import com.game.lottery.exception.AccountRestrictedException;
import com.game.lottery.exception.InsufficientPointsException;
import com.game.lottery.exception.UserHasDebtException;
import com.game.lottery.model.RedemptionRequest;
import com.game.lottery.service.ledger.PointsAccountService.UserAccounts;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.BDDMockito.given;

@ExtendWith(MockitoExtension.class)
class RedemptionLedgerOpsTest {

    private static final long R = 5000;

    @Mock
    private LedgerService ledgerService;
    @Captor
    private ArgumentCaptor<PostingSpec> specCaptor;
    @Captor
    private ArgumentCaptor<Function<LockedBalances, List<LedgerLeg>>> builderCaptor;

    private final UserAccounts ids = LedgerTestData.accounts();
    private final UUID txnId = UUID.randomUUID();
    private RedemptionLedgerOps ops;
    private RedemptionRequest redemption;

    @BeforeEach
    void setUp() {
        ops = new RedemptionLedgerOps(ledgerService);
        redemption = RedemptionRequest.builder()
                .id(UUID.randomUUID())
                .userId(UUID.randomUUID())
                .pointsCost(R)
                .status(RedemptionStatus.PENDING)
                .build();
        given(ledgerService.post(specCaptor.capture(), builderCaptor.capture())).willReturn(Optional.of(txnId));
    }

    @Test
    void reserve_shouldMoveAvailableToReserved() {
        assertThat(ops.reserve(redemption, "Gift card")).isEqualTo(txnId);

        PostingSpec spec = specCaptor.getValue();
        assertThat(spec.type()).isEqualTo(PointsTransactionType.REDEMPTION_RESERVE);
        assertThat(spec.referenceType()).isEqualTo(LedgerReferenceType.REDEMPTION);
        assertThat(spec.idempotencyKey()).isEqualTo("red:" + redemption.getId() + ":reserve");
        assertThat(spec.createdBy()).isEqualTo(redemption.getUserId());
        assertThat(legs(0, R, 0, 0)).containsExactly(new LedgerLeg(ids.available(), -R),
                new LedgerLeg(ids.reserved(), R));
    }

    @Test
    void reserve_shouldRefuse_whenLockedBalancesShowDebt() {
        ops.reserve(redemption, null);

        assertThatThrownBy(() -> legs(0, R * 2, 0, 1)).isInstanceOf(AccountRestrictedException.class);
    }

    @Test
    void reserve_shouldRefuse_whenLockedAvailableInsufficient() {
        ops.reserve(redemption, null);

        assertThatThrownBy(() -> legs(100_000, R - 1, 0, 0)).isInstanceOf(InsufficientPointsException.class);
    }

    @Test
    void fulfill_shouldMoveReservedToPayoutSink() {
        UUID adminId = UUID.randomUUID();

        ops.fulfill(redemption, null, adminId);

        assertThat(specCaptor.getValue().type()).isEqualTo(PointsTransactionType.REDEMPTION_FULFILL);
        assertThat(specCaptor.getValue().idempotencyKey()).isEqualTo("red:" + redemption.getId() + ":fulfill");
        assertThat(specCaptor.getValue().createdBy()).isEqualTo(adminId);
        assertThat(legs(0, 0, R, 0)).containsExactly(new LedgerLeg(ids.reserved(), -R),
                new LedgerLeg(SystemAccounts.REDEMPTION_PAYOUT_ID, R));
    }

    @Test
    void fulfill_shouldRefuse_whenLockedBalancesShowDebt() {
        ops.fulfill(redemption, null, UUID.randomUUID());

        assertThatThrownBy(() -> legs(0, 0, R, 300)).isInstanceOf(UserHasDebtException.class);
    }

    @Test
    void release_shouldSettleDebtFirst_whenUserHasDebt() {
        ops.release(redemption, "rejected", UUID.randomUUID());

        assertThat(specCaptor.getValue().type()).isEqualTo(PointsTransactionType.REDEMPTION_RELEASE);
        assertThat(specCaptor.getValue().idempotencyKey()).isEqualTo("red:" + redemption.getId() + ":release");
        assertThat(legs(0, 0, R, 300)).containsExactly(new LedgerLeg(ids.reserved(), -R),
                new LedgerLeg(ids.debt(), 300), new LedgerLeg(ids.available(), R - 300));
    }

    @Test
    void release_shouldReturnToAvailable_whenNoDebt() {
        ops.release(redemption, null, null);

        assertThat(legs(0, 0, R, 0)).containsExactly(new LedgerLeg(ids.reserved(), -R),
                new LedgerLeg(ids.available(), R));
    }

    private List<LedgerLeg> legs(long pending, long available, long reserved, long debt) {
        return builderCaptor.getValue().apply(LedgerTestData.balances(ids, pending, available, reserved, debt));
    }
}
