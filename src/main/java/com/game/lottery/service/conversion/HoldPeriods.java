package com.game.lottery.service.conversion;

/** Hold length of a credited conversion (spec 7.6.1 step 6). */
final class HoldPeriods {

    private HoldPeriods() {
    }

    /** {@code max(network.hold_days, min(recommended ?: 0, max-hold-days))} days. */
    static int holdDays(int networkHoldDays, Integer recommendedHoldDays, int maxHoldDays) {
        int recommended = recommendedHoldDays == null ? 0 : recommendedHoldDays;
        return Math.max(networkHoldDays, Math.min(recommended, maxHoldDays));
    }
}
