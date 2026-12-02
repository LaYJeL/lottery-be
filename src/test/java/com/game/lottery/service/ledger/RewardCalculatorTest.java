package com.game.lottery.service.ledger;

import com.game.lottery.config.PointsProperties;
import com.game.lottery.exception.CurrencyNotConfiguredException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RewardCalculatorTest {

    private static final BigDecimal MARGIN_30 = new BigDecimal("0.3000");

    private RewardCalculator calculator;

    @BeforeEach
    void setUp() {
        PointsProperties properties = new PointsProperties();
        properties.setPointsPerUnit(Map.of("USD", 1000L, "EUR", 1080L));
        calculator = new RewardCalculatorImpl(properties);
    }

    @Test
    void rewardPoints_shouldApplyMargin_whenOneDollar() {
        assertThat(calculator.rewardPoints(new BigDecimal("1.00"), "USD", MARGIN_30)).isEqualTo(700);
    }

    @Test
    void rewardPoints_shouldFloor_whenSubCentPayout() {
        // 0.0125 x 1000 x 0.7 = 8.75
        assertThat(calculator.rewardPoints(new BigDecimal("0.0125"), "USD", MARGIN_30)).isEqualTo(8);
    }

    @Test
    void rewardPoints_shouldReturnZero_whenPayoutZeroNegativeOrNull() {
        assertThat(calculator.rewardPoints(BigDecimal.ZERO, "USD", MARGIN_30)).isZero();
        assertThat(calculator.rewardPoints(new BigDecimal("-1.00"), "USD", MARGIN_30)).isZero();
        assertThat(calculator.rewardPoints(null, "USD", MARGIN_30)).isZero();
    }

    @Test
    void rewardPoints_shouldUseCurrencyRate_whenEur() {
        // 1.00 x 1080 x 0.7 = 756
        assertThat(calculator.rewardPoints(new BigDecimal("1.00"), "EUR", MARGIN_30)).isEqualTo(756);
    }

    @Test
    void rewardPoints_shouldThrow_whenCurrencyNotConfigured() {
        assertThatThrownBy(() -> calculator.rewardPoints(BigDecimal.ONE, "GBP", MARGIN_30))
                .isInstanceOf(CurrencyNotConfiguredException.class);
        assertThatThrownBy(() -> calculator.rewardPoints(BigDecimal.ONE, null, MARGIN_30))
                .isInstanceOf(CurrencyNotConfiguredException.class);
    }

    @Test
    void rewardPoints_shouldNormalizeToScaleFourFirst_whenPayoutHasMoreDecimals() {
        // 0.99995 -> 1.0000 (HALF_UP): points agree with the stored payout (1000), not with 999.95 -> 999
        assertThat(calculator.rewardPoints(new BigDecimal("0.99995"), "USD", BigDecimal.ZERO)).isEqualTo(1000);
        // 0.00005 -> 0.0001 -> 0.07 -> 0
        assertThat(calculator.rewardPoints(new BigDecimal("0.00005"), "USD", MARGIN_30)).isZero();
    }

    @Test
    void rewardPoints_shouldBeExact_whenBinaryFloatingPointWouldRoundDown() {
        // 0.29 x 1000 x 0.7 = 203 exactly (double arithmetic yields 202.99999...)
        assertThat(calculator.rewardPoints(new BigDecimal("0.29"), "USD", MARGIN_30)).isEqualTo(203);
    }
}
