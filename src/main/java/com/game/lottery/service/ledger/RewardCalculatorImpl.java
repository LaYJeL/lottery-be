package com.game.lottery.service.ledger;

import com.game.lottery.config.PointsProperties;
import com.game.lottery.exception.CurrencyNotConfiguredException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;

@Component
@RequiredArgsConstructor
public class RewardCalculatorImpl implements RewardCalculator {

    /** Payouts are normalized to this scale before anything is computed or stored (spec 3). */
    public static final int PAYOUT_SCALE = 4;

    private final PointsProperties pointsProperties;

    @Override
    public long rewardPoints(BigDecimal payout, String currency, BigDecimal margin) {
        Long pointsPerUnit = currency == null ? null : pointsProperties.getPointsPerUnit().get(currency);
        if (pointsPerUnit == null) {
            throw new CurrencyNotConfiguredException("No points rate configured for currency " + currency);
        }
        if (payout == null) {
            return 0;
        }
        BigDecimal normalized = payout.setScale(PAYOUT_SCALE, RoundingMode.HALF_UP);
        if (normalized.signum() <= 0) {
            return 0;
        }
        return normalized
                .multiply(BigDecimal.valueOf(pointsPerUnit))
                .multiply(BigDecimal.ONE.subtract(margin))
                .setScale(0, RoundingMode.FLOOR)
                .longValueExact();
    }
}
