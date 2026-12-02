package com.game.lottery.service.redemption;

import com.game.lottery.dto.admin.AdminUserStatsDto;
import com.game.lottery.enums.AccountStatus;
import com.game.lottery.enums.PointsAccountType;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Batch-loads the user context of admin redemption rows (spec 9.2 {@code userStats}) with exactly three queries for
 * any number of users: one conversion aggregate, the points accounts, and the users with profile and onboarding.
 */
@Component
@RequiredArgsConstructor
public class AdminUserStatsQuery {

    static final Duration RELEASED_WINDOW = Duration.ofDays(7);

    private static final String CONVERSIONS_SQL = """
            SELECT user_id,
                   count(*) FILTER (WHERE status = 'APPROVED')                     AS approved,
                   count(*) FILTER (WHERE status = 'REVERSED')                     AS reversed,
                   count(*) FILTER (WHERE status = 'UNDER_REVIEW')                 AS under_review,
                   COALESCE(SUM(reward_points) FILTER (WHERE status IN ('PENDING', 'APPROVED')), 0) AS lifetime,
                   COALESCE(SUM(reward_points) FILTER (WHERE status = 'APPROVED' AND approved_at >= :releasedSince), 0)
                                                                                   AS released_recently
            FROM lottery.conversions WHERE user_id IN (:ids) GROUP BY user_id
            """;
    private static final String ACCOUNTS_SQL =
            "SELECT user_id, type, balance FROM lottery.points_accounts WHERE user_id IN (:ids)";
    private static final String USERS_SQL = """
            SELECT u.id, u.account_status, u.created_at, p.email, p.phone, COALESCE(o.phone_verified, FALSE) AS phone_verified
            FROM lottery.users u
            LEFT JOIN lottery.user_profiles p ON p.user_id = u.id
            LEFT JOIN lottery.user_onboardings o ON o.user_id = u.id
            WHERE u.id IN (:ids)
            """;

    /** Everything an admin redemption row shows about its user. */
    public record UserContext(String email, String phone, boolean phoneVerified, AccountStatus accountStatus,
            AdminUserStatsDto stats) {
    }

    private record ConversionCounts(long approved, long reversed, long underReview, long lifetime,
            long releasedRecently) {
        static final ConversionCounts NONE = new ConversionCounts(0, 0, 0, 0, 0);
    }

    private record UserRow(AccountStatus status, Instant createdAt, String email, String phone,
            boolean phoneVerified) {
    }

    private final NamedParameterJdbcTemplate jdbcTemplate;

    /** Context per user id; users that do not exist are missing from the map. */
    @Transactional(readOnly = true)
    public Map<UUID, UserContext> load(Collection<UUID> userIds, Instant now) {
        Map<UUID, UserContext> result = new HashMap<>();
        if (userIds.isEmpty()) {
            return result;
        }
        Map<String, Object> params = Map.of("ids", userIds,
                "releasedSince", now.minus(RELEASED_WINDOW).atOffset(ZoneOffset.UTC));

        Map<UUID, ConversionCounts> conversions = new HashMap<>();
        jdbcTemplate.query(CONVERSIONS_SQL, params, rs -> {
            conversions.put(rs.getObject("user_id", UUID.class), new ConversionCounts(rs.getLong("approved"),
                    rs.getLong("reversed"), rs.getLong("under_review"), rs.getLong("lifetime"),
                    rs.getLong("released_recently")));
        });
        Map<UUID, Map<PointsAccountType, Long>> balances = new HashMap<>();
        jdbcTemplate.query(ACCOUNTS_SQL, params, rs -> {
            balances.computeIfAbsent(rs.getObject("user_id", UUID.class), id -> new HashMap<>())
                    .put(PointsAccountType.valueOf(rs.getString("type")), rs.getLong("balance"));
        });
        Map<UUID, UserRow> users = new HashMap<>();
        jdbcTemplate.query(USERS_SQL, params, rs -> {
            users.put(rs.getObject("id", UUID.class), new UserRow(AccountStatus.valueOf(rs.getString("account_status")),
                    rs.getObject("created_at", OffsetDateTime.class).toInstant(), rs.getString("email"),
                    rs.getString("phone"), rs.getBoolean("phone_verified")));
        });

        users.forEach((id, user) -> {
            ConversionCounts counts = conversions.getOrDefault(id, ConversionCounts.NONE);
            Map<PointsAccountType, Long> accounts = balances.getOrDefault(id, Map.of());
            AdminUserStatsDto stats = new AdminUserStatsDto(user.createdAt(), counts.approved(), counts.reversed(),
                    counts.underReview(), accounts.getOrDefault(PointsAccountType.USER_PENDING, 0L),
                    accounts.getOrDefault(PointsAccountType.USER_AVAILABLE, 0L),
                    Math.abs(accounts.getOrDefault(PointsAccountType.USER_DEBT, 0L)), counts.lifetime(),
                    counts.releasedRecently());
            result.put(id, new UserContext(user.email(), user.phone(), user.phoneVerified(), user.status(), stats));
        });
        return result;
    }
}
