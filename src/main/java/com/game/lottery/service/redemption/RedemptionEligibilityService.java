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
import com.game.lottery.exception.UserNotFoundException;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Redemption eligibility rules (spec 8.2 step 4), shared by {@code POST /redemptions} (first failing rule → error
 * code, inside the create transaction) and {@code GET /redemptions/eligibility} (all failing rules as reasons). Reads
 * without locks; the ledger re-checks debt and availability on locked balances when reserving.
 */
@Service
@RequiredArgsConstructor
public class RedemptionEligibilityService {

    static final Duration DAY = Duration.ofHours(24);
    static final Duration WEEK = Duration.ofDays(7);

    private static final String USER_SQL = """
            SELECT u.account_status, u.created_at, COALESCE(o.phone_verified, FALSE) AS phone_verified
            FROM lottery.users u LEFT JOIN lottery.user_onboardings o ON o.user_id = u.id
            WHERE u.id = :userId
            """;
    private static final String CONVERSIONS_SQL = """
            SELECT COALESCE(SUM(reward_points), 0) AS lifetime,
                   COALESCE(SUM(reward_points) FILTER (WHERE created_at <= :maturedBefore), 0) AS matured
            FROM lottery.conversions WHERE user_id = :userId AND status IN ('PENDING', 'APPROVED')
            """;
    private static final String REDEMPTIONS_SQL = """
            SELECT COALESCE(SUM(points_cost) FILTER (WHERE status IN ('PENDING', 'APPROVED')
                                                     AND created_at >= :dayAgo), 0) AS used_daily,
                   COALESCE(SUM(points_cost) FILTER (WHERE status IN ('PENDING', 'APPROVED')
                                                     AND created_at >= :weekAgo), 0) AS used_weekly,
                   count(*) FILTER (WHERE status = 'PENDING') AS pending
            FROM lottery.redemption_requests WHERE user_id = :userId
            """;
    private static final String DEBT_SQL = """
            SELECT COALESCE(SUM(balance), 0) FROM lottery.points_accounts
            WHERE user_id = :userId AND type = 'USER_DEBT'
            """;

    /** Raw inputs of the rules at {@code now}. {@code debt} is positive. */
    public record Evaluation(AccountStatus accountStatus, boolean phoneVerified, long debt, Instant eligibleFrom,
            boolean accountTooNew, long lifetimePoints, long maturedPoints, boolean pendingExists, long usedDaily,
            long usedWeekly) {
    }

    private final NamedParameterJdbcTemplate jdbcTemplate;
    private final RedemptionProperties properties;
    private final Clock clock;

    /** {@code GET /api/v1/redemptions/eligibility}. */
    @Transactional(readOnly = true)
    public RedemptionEligibilityDto getEligibility(UUID userId) {
        return toDto(evaluate(userId, Instant.now(clock)));
    }

    /** Reads the rule inputs (no locks); joins the caller's transaction if there is one. */
    public Evaluation evaluate(UUID userId, Instant now) {
        Map<String, Object> userParam = Map.of("userId", userId);
        List<Evaluation> users = jdbcTemplate.query(USER_SQL, userParam, (rs, i) -> {
            Instant createdAt = rs.getObject("created_at", OffsetDateTime.class).toInstant();
            Instant eligibleFrom = createdAt.plus(Duration.ofDays(properties.getMinAccountAgeDays()));
            return new Evaluation(AccountStatus.valueOf(rs.getString("account_status")),
                    rs.getBoolean("phone_verified"), 0, eligibleFrom, now.isBefore(eligibleFrom), 0, 0, false, 0, 0);
        });
        if (users.isEmpty()) {
            throw new UserNotFoundException("User not found: " + userId);
        }
        Evaluation user = users.get(0);

        Map<String, Object> conversionParams = Map.of("userId", userId,
                "maturedBefore", utc(now.minus(Duration.ofDays(properties.getMaturedCreditAgeDays()))));
        long[] credits = jdbcTemplate.queryForObject(CONVERSIONS_SQL, conversionParams,
                (rs, i) -> new long[] { rs.getLong("lifetime"), rs.getLong("matured") });

        Map<String, Object> redemptionParams = Map.of("userId", userId, "dayAgo", utc(now.minus(DAY)),
                "weekAgo", utc(now.minus(WEEK)));
        long[] redemptions = jdbcTemplate.queryForObject(REDEMPTIONS_SQL, redemptionParams,
                (rs, i) -> new long[] { rs.getLong("used_daily"), rs.getLong("used_weekly"), rs.getLong("pending") });

        Long debtBalance = jdbcTemplate.queryForObject(DEBT_SQL, userParam, Long.class);
        long debt = debtBalance == null ? 0 : Math.abs(debtBalance);

        return new Evaluation(user.accountStatus(), user.phoneVerified(), debt, user.eligibleFrom(),
                user.accountTooNew(), credits[0], credits[1], redemptions[2] > 0, redemptions[0], redemptions[1]);
    }

    /** All failing rules, in the order of spec 8.2 step 4 (with {@code HAS_DEBT} after the account status). */
    public RedemptionEligibilityDto toDto(Evaluation e) {
        List<RedemptionBlockReason> reasons = new ArrayList<>();
        if (e.accountStatus() != AccountStatus.ACTIVE) {
            reasons.add(RedemptionBlockReason.ACCOUNT_RESTRICTED);
        }
        if (e.debt() > 0) {
            reasons.add(RedemptionBlockReason.HAS_DEBT);
        }
        if (properties.isRequirePhoneVerification() && !e.phoneVerified()) {
            reasons.add(RedemptionBlockReason.PHONE_NOT_VERIFIED);
        }
        if (e.accountTooNew()) {
            reasons.add(RedemptionBlockReason.ACCOUNT_TOO_NEW);
        }
        if (!maturedShareMet(e)) {
            reasons.add(RedemptionBlockReason.INSUFFICIENT_MATURED_POINTS);
        }
        if (e.pendingExists()) {
            reasons.add(RedemptionBlockReason.PENDING_EXISTS);
        }
        long remainingDaily = Math.max(0, properties.getMaxPointsPerDay() - e.usedDaily());
        long remainingWeekly = Math.max(0, properties.getMaxPointsPerWeek() - e.usedWeekly());
        if (Math.min(remainingDaily, remainingWeekly) < properties.getMinPoints()) {
            reasons.add(RedemptionBlockReason.CAP_REACHED);
        }
        return new RedemptionEligibilityDto(reasons.isEmpty(), List.copyOf(reasons),
                e.accountTooNew() ? e.eligibleFrom() : null, remainingDaily, remainingWeekly,
                properties.getMinPoints());
    }

    /**
     * Throws for the first failing rule of spec 8.2 step 4 for a redemption of {@code cost} points. Debt is checked
     * by the reserve posting on locked balances (403 {@code ACCOUNT_RESTRICTED}).
     */
    public void requireEligible(Evaluation e, long cost) {
        if (e.accountStatus() != AccountStatus.ACTIVE) {
            throw new AccountRestrictedException("Redemption is not available for this account");
        }
        if (properties.isRequirePhoneVerification() && !e.phoneVerified()) {
            throw new PhoneNotVerifiedException("Verify your phone number before redeeming points");
        }
        if (e.accountTooNew()) {
            throw new RedemptionNotEligibleException("Redemption is available for accounts older than "
                    + properties.getMinAccountAgeDays() + " days, from " + e.eligibleFrom(), e.eligibleFrom());
        }
        if (!maturedShareMet(e)) {
            throw new RedemptionNotEligibleException("Not enough of your points are older than "
                    + properties.getMaturedCreditAgeDays() + " days yet", null);
        }
        if (e.pendingExists()) {
            throw new RedemptionLimitExceededException("You already have a pending redemption");
        }
        if (e.usedDaily() + cost > properties.getMaxPointsPerDay()
                || e.usedWeekly() + cost > properties.getMaxPointsPerWeek()) {
            throw new RedemptionCapExceededException("This redemption exceeds your daily or weekly limit");
        }
    }

    /** {@code lifetime == 0 || matured >= lifetime × min-matured-credit-share}. */
    private boolean maturedShareMet(Evaluation e) {
        if (e.lifetimePoints() <= 0) {
            return true;
        }
        BigDecimal required = BigDecimal.valueOf(e.lifetimePoints()).multiply(properties.getMinMaturedCreditShare());
        return BigDecimal.valueOf(e.maturedPoints()).compareTo(required) >= 0;
    }

    private static OffsetDateTime utc(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }
}
