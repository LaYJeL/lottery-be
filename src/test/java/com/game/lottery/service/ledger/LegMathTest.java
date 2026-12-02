package com.game.lottery.service.ledger;

import com.game.lottery.service.ledger.PointsAccountService.UserAccounts;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class LegMathTest {

    private final UserAccounts ids = LedgerTestData.accounts();

    @Test
    void settleDebt_shouldSettleDebtFirst_whenDebtSmallerThanAmount() {
        LockedBalances locked = LedgerTestData.balances(ids, 0, 0, 0, 300);

        assertThat(LegMath.settleDebt(700, locked)).containsExactly(
                new LedgerLeg(ids.debt(), 300), new LedgerLeg(ids.available(), 400));
    }

    @Test
    void settleDebt_shouldCreditAvailableOnly_whenNoDebt() {
        LockedBalances locked = LedgerTestData.balances(ids, 0, 50, 0, 0);

        assertThat(LegMath.settleDebt(700, locked)).containsExactly(new LedgerLeg(ids.available(), 700));
    }

    @Test
    void settleDebt_shouldSettleDebtOnly_whenDebtLargerThanAmount() {
        LockedBalances locked = LedgerTestData.balances(ids, 0, 0, 0, 1000);

        assertThat(LegMath.settleDebt(700, locked)).containsExactly(new LedgerLeg(ids.debt(), 700));
    }

    @Test
    void clawback_shouldSplitIntoAvailableAndDebt_whenAvailableTooSmall() {
        LockedBalances locked = LedgerTestData.balances(ids, 900, 200, 400, 0);

        assertThat(LegMath.clawback(700, locked)).containsExactly(
                new LedgerLeg(ids.available(), -200), new LedgerLeg(ids.debt(), -500));
        assertThat(LegMath.clawbackSplit(700, locked)).isEqualTo(new LegMath.Clawback(200, 500));
    }

    @Test
    void clawback_shouldTakeFromAvailableOnly_whenEnoughAvailable() {
        LockedBalances locked = LedgerTestData.balances(ids, 0, 1000, 0, 0);

        assertThat(LegMath.clawback(700, locked)).containsExactly(new LedgerLeg(ids.available(), -700));
    }

    @Test
    void clawback_shouldCreateDebtOnly_whenNothingAvailable() {
        LockedBalances locked = LedgerTestData.balances(ids, 0, 0, 0, 100);

        assertThat(LegMath.clawback(700, locked)).containsExactly(new LedgerLeg(ids.debt(), -700));
    }
}
