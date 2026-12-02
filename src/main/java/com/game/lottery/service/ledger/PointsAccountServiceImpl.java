package com.game.lottery.service.ledger;

import com.game.lottery.enums.PointsAccountType;
import com.game.lottery.exception.LedgerInvariantViolationException;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.EnumMap;
import java.util.Map;
import java.util.UUID;

/**
 * Creates user accounts with a native upsert (spec 6.1). Accounts are never written through JPA.
 */
@Service
@RequiredArgsConstructor
public class PointsAccountServiceImpl implements PointsAccountService {

    static final String SELECT_ACCOUNT_IDS = "SELECT id, type FROM lottery.points_accounts WHERE user_id = ?";
    static final String UPSERT_ACCOUNTS = """
            INSERT INTO lottery.points_accounts (id, user_id, type, balance, version, created_at, modified_at)
            VALUES (?, ?, 'USER_PENDING', 0, 0, now(), now()),
                   (?, ?, 'USER_AVAILABLE', 0, 0, now(), now()),
                   (?, ?, 'USER_REDEEM_RESERVED', 0, 0, now(), now()),
                   (?, ?, 'USER_DEBT', 0, 0, now(), now())
            ON CONFLICT (user_id, type) DO NOTHING
            """;
    private static final int USER_ACCOUNT_TYPES = 4;

    private final JdbcTemplate jdbcTemplate;

    @Override
    @Transactional
    public UserAccounts ensureUserAccounts(UUID userId) {
        Map<PointsAccountType, UUID> ids = loadIds(userId);
        if (ids.size() < USER_ACCOUNT_TYPES) {
            jdbcTemplate.update(UPSERT_ACCOUNTS,
                    UUID.randomUUID(), userId, UUID.randomUUID(), userId,
                    UUID.randomUUID(), userId, UUID.randomUUID(), userId);
            ids = loadIds(userId);
        }
        if (ids.size() != USER_ACCOUNT_TYPES) {
            throw new LedgerInvariantViolationException("User " + userId + " has " + ids.size() + " points accounts");
        }
        return new UserAccounts(ids.get(PointsAccountType.USER_PENDING), ids.get(PointsAccountType.USER_AVAILABLE),
                ids.get(PointsAccountType.USER_REDEEM_RESERVED), ids.get(PointsAccountType.USER_DEBT));
    }

    private Map<PointsAccountType, UUID> loadIds(UUID userId) {
        Map<PointsAccountType, UUID> ids = new EnumMap<>(PointsAccountType.class);
        jdbcTemplate.query(SELECT_ACCOUNT_IDS, rs -> {
            ids.put(PointsAccountType.valueOf(rs.getString("type")), rs.getObject("id", UUID.class));
        }, userId);
        return ids;
    }
}
