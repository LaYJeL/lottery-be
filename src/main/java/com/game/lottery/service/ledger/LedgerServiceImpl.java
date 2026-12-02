package com.game.lottery.service.ledger;

import com.game.lottery.enums.LedgerReferenceType;
import com.game.lottery.enums.PointsAccountType;
import com.game.lottery.exception.DuplicateLedgerTransactionException;
import com.game.lottery.exception.InsufficientPointsException;
import com.game.lottery.exception.LedgerInvariantViolationException;
import com.game.lottery.service.ledger.PointsAccountService.UserAccounts;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Metrics;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;

/**
 * JDBC implementation of the lock-then-compute ledger (spec 6.5, 6.6). Balances are read under {@code FOR UPDATE},
 * the legs are computed from exactly those values, and the cached user balances are changed by SQL increments in the
 * same transaction as the entries. System accounts are never locked or updated.
 */
@Slf4j
@Service
public class LedgerServiceImpl implements LedgerService {

    static final String LOCK_ACCOUNTS =
            "SELECT id, type, balance FROM lottery.points_accounts WHERE user_id = ? ORDER BY id FOR UPDATE";
    static final String SELECT_IDEMPOTENCY_KEY = "SELECT 1 FROM lottery.points_transactions WHERE idempotency_key = ?";
    static final String UPDATE_BALANCE = "UPDATE lottery.points_accounts SET balance = balance + ?, "
            + "version = version + 1, modified_at = now() WHERE id = ? RETURNING balance";
    static final String INSERT_TRANSACTION = "INSERT INTO lottery.points_transactions "
            + "(id, type, reference_type, reference_id, idempotency_key, description, created_at, created_by) "
            + "VALUES (?, ?, ?, ?, ?, ?, ?, ?)";
    static final String INSERT_ENTRY = "INSERT INTO lottery.points_ledger_entries "
            + "(id, transaction_id, account_id, amount, balance_after, created_at) VALUES (?, ?, ?, ?, ?, ?)";
    static final String IDEMPOTENCY_COLLISION_METRIC = "ledger.idempotency_collision";
    private static final int MAX_DESCRIPTION_LENGTH = 255;
    private static final int USER_ACCOUNT_TYPES = 4;

    private final JdbcTemplate jdbcTemplate;
    private final PointsAccountService pointsAccountService;
    private final Clock clock;
    private final MeterRegistry meterRegistry;

    public LedgerServiceImpl(JdbcTemplate jdbcTemplate, PointsAccountService pointsAccountService, Clock clock,
            ObjectProvider<MeterRegistry> meterRegistry) {
        this.jdbcTemplate = jdbcTemplate;
        this.pointsAccountService = pointsAccountService;
        this.clock = clock;
        this.meterRegistry = meterRegistry.getIfAvailable(() -> Metrics.globalRegistry);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<UUID> post(PostingSpec spec, Function<LockedBalances, List<LedgerLeg>> legBuilder) {
        UserAccounts ids = pointsAccountService.ensureUserAccounts(spec.userId());
        LockedBalances locked = lockAccounts(spec.userId(), ids);

        if (!jdbcTemplate.queryForList(SELECT_IDEMPOTENCY_KEY, Integer.class, spec.idempotencyKey()).isEmpty()) {
            meterRegistry.counter(IDEMPOTENCY_COLLISION_METRIC).increment();
            log.error("Ledger idempotency collision key={} userId={} referenceId={}", spec.idempotencyKey(),
                    spec.userId(), spec.referenceId());
            throw new DuplicateLedgerTransactionException(
                    "Ledger transaction already posted for key " + spec.idempotencyKey());
        }

        List<LedgerLeg> requested = legBuilder.apply(locked);
        if (requested == null || requested.isEmpty()) {
            return Optional.empty();
        }
        Map<UUID, Long> legs = mergeAndValidate(spec, ids, requested);
        checkResultingBalances(spec, locked, legs);
        return Optional.of(write(spec, ids, legs));
    }

    private LockedBalances lockAccounts(UUID userId, UserAccounts ids) {
        Map<PointsAccountType, Long> balances = new EnumMap<>(PointsAccountType.class);
        jdbcTemplate.query(LOCK_ACCOUNTS, rs -> {
            UUID id = rs.getObject("id", UUID.class);
            if (!ids.contains(id)) {
                throw new LedgerInvariantViolationException("Unexpected points account " + id + " of user " + userId);
            }
            balances.put(PointsAccountType.valueOf(rs.getString("type")), rs.getLong("balance"));
        }, userId);
        if (balances.size() != USER_ACCOUNT_TYPES) {
            throw new LedgerInvariantViolationException("Could not lock the points accounts of user " + userId);
        }
        return new LockedBalances(ids,
                balances.get(PointsAccountType.USER_PENDING),
                balances.get(PointsAccountType.USER_AVAILABLE),
                balances.get(PointsAccountType.USER_REDEEM_RESERVED),
                Math.abs(balances.get(PointsAccountType.USER_DEBT)));
    }

    /** Merges legs per account, drops zero legs and enforces I1 and account ownership. */
    private static Map<UUID, Long> mergeAndValidate(PostingSpec spec, UserAccounts ids, List<LedgerLeg> requested) {
        Map<UUID, Long> merged = new LinkedHashMap<>();
        for (LedgerLeg leg : requested) {
            if (leg == null || leg.accountId() == null) {
                throw new LedgerInvariantViolationException("Leg without account in " + spec.idempotencyKey());
            }
            if (!ids.contains(leg.accountId()) && !SystemAccounts.isSystemAccount(leg.accountId())) {
                throw new LedgerInvariantViolationException(
                        "Leg on foreign account " + leg.accountId() + " in " + spec.idempotencyKey());
            }
            merged.merge(leg.accountId(), leg.amount(), Math::addExact);
        }
        merged.values().removeIf(amount -> amount == 0);
        if (merged.size() < 2) {
            throw new LedgerInvariantViolationException("Posting " + spec.idempotencyKey() + " has fewer than 2 legs");
        }
        long sum = merged.values().stream().mapToLong(Long::longValue).reduce(0, Math::addExact);
        if (sum != 0) {
            throw new LedgerInvariantViolationException("Unbalanced posting " + spec.idempotencyKey() + " sum=" + sum);
        }
        return merged;
    }

    /** I4 pre-check against the locked values (the DB CHECK constraints are the backstop). */
    private static void checkResultingBalances(PostingSpec spec, LockedBalances locked, Map<UUID, Long> legs) {
        UserAccounts ids = locked.ids();
        long pending = locked.pending() + legs.getOrDefault(ids.pending(), 0L);
        long available = locked.available() + legs.getOrDefault(ids.available(), 0L);
        long reserved = locked.reserved() + legs.getOrDefault(ids.reserved(), 0L);
        long debtBalance = -locked.debt() + legs.getOrDefault(ids.debt(), 0L);
        if (pending < 0 || available < 0 || reserved < 0 || debtBalance > 0) {
            throw new InsufficientPointsException("Not enough points for this operation");
        }
        boolean touchesAvailableOrDebt = legs.containsKey(ids.available()) || legs.containsKey(ids.debt());
        if (touchesAvailableOrDebt && debtBalance < 0 && available > 0) {
            throw new LedgerInvariantViolationException(
                    "Posting " + spec.idempotencyKey() + " would leave available points while the user has debt");
        }
    }

    private UUID write(PostingSpec spec, UserAccounts ids, Map<UUID, Long> legs) {
        UUID transactionId = UUID.randomUUID();
        Timestamp now = Timestamp.from(Instant.now(clock));
        Map<UUID, Long> balanceAfter = new LinkedHashMap<>();
        for (Map.Entry<UUID, Long> leg : legs.entrySet()) {
            if (ids.contains(leg.getKey())) {
                balanceAfter.put(leg.getKey(),
                        jdbcTemplate.queryForObject(UPDATE_BALANCE, Long.class, leg.getValue(), leg.getKey()));
            }
        }
        jdbcTemplate.update(INSERT_TRANSACTION, transactionId, spec.type().name(), spec.referenceType().name(),
                spec.referenceId(), spec.idempotencyKey(), truncate(spec.description()), now, spec.createdBy());
        List<String> logged = new ArrayList<>();
        for (Map.Entry<UUID, Long> leg : legs.entrySet()) {
            Long after = balanceAfter.get(leg.getKey());
            jdbcTemplate.update(INSERT_ENTRY, UUID.randomUUID(), transactionId, leg.getKey(), leg.getValue(), after,
                    now);
            logged.add(leg.getKey() + ":" + leg.getValue() + (after != null ? "->" + after : ""));
        }
        logPosting(spec, transactionId, logged);
        return transactionId;
    }

    private static void logPosting(PostingSpec spec, UUID transactionId, List<String> legs) {
        String referenceKey = spec.referenceType() == LedgerReferenceType.CONVERSION ? "conversionId" : "redemptionId";
        try (MDC.MDCCloseable u = MDC.putCloseable("userId", String.valueOf(spec.userId()));
             MDC.MDCCloseable t = MDC.putCloseable("transactionId", transactionId.toString());
             MDC.MDCCloseable r = MDC.putCloseable(referenceKey, String.valueOf(spec.referenceId()))) {
            log.info("Points posted type={} key={} userId={} transactionId={} legs={}", spec.type(),
                    spec.idempotencyKey(), spec.userId(), transactionId, legs);
        }
    }

    private static String truncate(String description) {
        if (description == null || description.length() <= MAX_DESCRIPTION_LENGTH) {
            return description;
        }
        return description.substring(0, MAX_DESCRIPTION_LENGTH);
    }
}
