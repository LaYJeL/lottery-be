package com.game.lottery.service.ledger;

import java.math.BigDecimal;

/** Points for a conversion payout (spec 3, 6.6). */
public interface RewardCalculator {

    /**
     * {@code floor(payout × pointsPerUnit[currency] × (1 − margin))} with the payout first normalized to scale 4
     * ({@code HALF_UP}); 0 for {@code payout <= 0}. No floating point.
     *
     * @throws com.game.lottery.exception.CurrencyNotConfiguredException currency missing in
     *                                                                    {@code app.points.points-per-unit}
     */
    long rewardPoints(BigDecimal payout, String currency, BigDecimal margin);
}
