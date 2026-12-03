package com.game.lottery.service.redemption;

import com.game.lottery.config.RedemptionProperties;
import com.game.lottery.dto.redemption.RedemptionEligibilityDto;
import com.game.lottery.enums.AccountStatus;
import com.game.lottery.enums.RedemptionBlockReason;
import com.game.lottery.exception.AccountRestrictedException;
import com.game.lottery.exception.PhoneNotVerifiedException;
import com.game.lottery.exception.RedemptionCapExceededException;
import com.game.lottery.exception.RedemptionLimitExceededException;
import com.game.lottery.exception.RedemptionNotEligibleException;
import com.game.lottery.service.redemption.RedemptionEligibilityService.Evaluation;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Rule logic of spec 8.2 step 4 on prepared inputs; the SQL that reads them is covered by RedemptionFlowIT. */
@ExtendWith(MockitoExtension.class)
class RedemptionEligibilityServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-02T10:00:00Z");
    private static final Instant ELIGIBLE_FROM = Instant.parse("2027-01-16T10:00:00Z");

    @Mock
    private NamedParameterJdbcTemplate jdbcTemplate;

    private final RedemptionProperties properties = new RedemptionProperties();
    private RedemptionEligibilityService service;

    @BeforeEach
    void setUp() {
        service = new RedemptionEligibilityService(jdbcTemplate, properties, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    void toDto_shouldBeEligibleWithFullCaps_whenEveryRulePasses() {
        RedemptionEligibilityDto dto = service.toDto(eligible());

        assertThat(dto.eligible()).isTrue();
        assertThat(dto.reasons()).isEmpty();
        assertThat(dto.eligibleFrom()).isNull();
        assertThat(dto.remainingDailyPoints()).isEqualTo(50_000);
        assertThat(dto.remainingWeeklyPoints()).isEqualTo(100_000);
        assertThat(dto.minRedemptionPoints()).isEqualTo(5_000);
    }

    @Test
    void toDto_shouldListEveryFailingReason_inRuleOrder() {
        Evaluation all = new Evaluation(AccountStatus.BLOCKED, false, 300, ELIGIBLE_FROM, true, 10_000, 1_000, true,
                46_000, 46_000);

        RedemptionEligibilityDto dto = service.toDto(all);

        assertThat(dto.eligible()).isFalse();
        assertThat(dto.reasons()).containsExactly(RedemptionBlockReason.ACCOUNT_RESTRICTED,
                RedemptionBlockReason.HAS_DEBT, RedemptionBlockReason.PHONE_NOT_VERIFIED,
                RedemptionBlockReason.ACCOUNT_TOO_NEW, RedemptionBlockReason.INSUFFICIENT_MATURED_POINTS,
                RedemptionBlockReason.PENDING_EXISTS, RedemptionBlockReason.CAP_REACHED);
        assertThat(dto.eligibleFrom()).isEqualTo(ELIGIBLE_FROM);
        assertThat(dto.remainingDailyPoints()).isEqualTo(4_000);
        assertThat(dto.remainingWeeklyPoints()).isEqualTo(54_000);
    }

    @Test
    void toDto_shouldReportCapReached_whenWeeklyRemainingBelowMinimum() {
        Evaluation weekly = new Evaluation(AccountStatus.ACTIVE, true, 0, ELIGIBLE_FROM, false, 0, 0, false, 0,
                96_000);

        RedemptionEligibilityDto dto = service.toDto(weekly);

        assertThat(dto.reasons()).containsExactly(RedemptionBlockReason.CAP_REACHED);
        assertThat(dto.remainingDailyPoints()).isEqualTo(50_000);
        assertThat(dto.remainingWeeklyPoints()).isEqualTo(4_000);
        assertThat(dto.eligibleFrom()).isNull();
    }

    @Test
    void toDto_shouldNotRequirePhone_whenPhoneVerificationDisabled() {
        properties.setRequirePhoneVerification(false);
        Evaluation noPhone = new Evaluation(AccountStatus.ACTIVE, false, 0, ELIGIBLE_FROM, false, 0, 0, false, 0, 0);

        assertThat(service.toDto(noPhone).eligible()).isTrue();
        assertThatCode(() -> service.requireEligible(noPhone, 5_000)).doesNotThrowAnyException();
    }

    @Test
    void toDto_shouldAcceptExactlyHalfMatured_andRejectJustBelow() {
        Evaluation half = new Evaluation(AccountStatus.ACTIVE, true, 0, ELIGIBLE_FROM, false, 10_001, 5_001, false,
                0, 0);
        Evaluation below = new Evaluation(AccountStatus.ACTIVE, true, 0, ELIGIBLE_FROM, false, 10_001, 5_000, false,
                0, 0);

        assertThat(service.toDto(half).eligible()).isTrue();
        assertThat(service.toDto(below).reasons()).containsExactly(RedemptionBlockReason.INSUFFICIENT_MATURED_POINTS);
    }

    @Test
    void requireEligible_shouldThrowFirstFailingRule_inSpecOrder() {
        assertThatThrownBy(() -> service.requireEligible(new Evaluation(AccountStatus.BLOCKED, false, 0,
                ELIGIBLE_FROM, true, 10, 0, true, 50_000, 100_000), 5_000))
                .isInstanceOf(AccountRestrictedException.class);
        assertThatThrownBy(() -> service.requireEligible(new Evaluation(AccountStatus.ACTIVE, false, 0,
                ELIGIBLE_FROM, true, 10, 0, true, 50_000, 100_000), 5_000))
                .isInstanceOf(PhoneNotVerifiedException.class);
        assertThatThrownBy(() -> service.requireEligible(new Evaluation(AccountStatus.ACTIVE, true, 0,
                ELIGIBLE_FROM, true, 10, 0, true, 50_000, 100_000), 5_000))
                .isInstanceOfSatisfying(RedemptionNotEligibleException.class,
                        ex -> assertThat(ex.getEligibleFrom()).isEqualTo(ELIGIBLE_FROM));
        assertThatThrownBy(() -> service.requireEligible(new Evaluation(AccountStatus.ACTIVE, true, 0,
                ELIGIBLE_FROM, false, 10, 0, true, 50_000, 100_000), 5_000))
                .isInstanceOfSatisfying(RedemptionNotEligibleException.class,
                        ex -> assertThat(ex.getEligibleFrom()).isNull());
        assertThatThrownBy(() -> service.requireEligible(new Evaluation(AccountStatus.ACTIVE, true, 0,
                ELIGIBLE_FROM, false, 0, 0, true, 50_000, 100_000), 5_000))
                .isInstanceOf(RedemptionLimitExceededException.class);
        assertThatThrownBy(() -> service.requireEligible(new Evaluation(AccountStatus.ACTIVE, true, 0,
                ELIGIBLE_FROM, false, 0, 0, false, 45_001, 45_001), 5_000))
                .isInstanceOf(RedemptionCapExceededException.class);
        assertThatThrownBy(() -> service.requireEligible(new Evaluation(AccountStatus.ACTIVE, true, 0,
                ELIGIBLE_FROM, false, 0, 0, false, 0, 95_001), 5_000))
                .isInstanceOf(RedemptionCapExceededException.class);
    }

    @Test
    void requireEligible_shouldPass_whenCostExactlyReachesTheCaps() {
        Evaluation atCap = new Evaluation(AccountStatus.ACTIVE, true, 0, ELIGIBLE_FROM, false, 0, 0, false, 45_000,
                95_000);

        assertThatCode(() -> service.requireEligible(atCap, 5_000)).doesNotThrowAnyException();
    }

    @Test
    void requireEligible_shouldLeaveDebtToTheLedger() {
        Evaluation withDebt = new Evaluation(AccountStatus.ACTIVE, true, 500, ELIGIBLE_FROM, false, 0, 0, false, 0,
                0);

        assertThatCode(() -> service.requireEligible(withDebt, 5_000)).doesNotThrowAnyException();
        assertThat(service.toDto(withDebt).reasons()).containsExactly(RedemptionBlockReason.HAS_DEBT);
    }

    private static Evaluation eligible() {
        return new Evaluation(AccountStatus.ACTIVE, true, 0, ELIGIBLE_FROM, false, 20_000, 20_000, false, 0, 0);
    }
}
