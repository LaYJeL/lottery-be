package com.game.lottery.service.offerwall;

import com.game.lottery.exception.OfferwallIdentityConflictException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigInteger;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Pseudonymous per-network offerwall user ids (spec 7.4): 128 random bits from {@link SecureRandom}, base62,
 * left-padded with {@code 0} to 22 characters. Creation is race-safe: an upsert that ignores conflicts, then a read
 * of the winner. A collision on the uid itself (astronomically unlikely) is retried once with a new value.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OfferwallIdentityService {

    static final int UID_LENGTH = 22;
    private static final int RANDOM_BYTES = 16;
    private static final int MAX_ATTEMPTS = 2;
    private static final char[] BASE62 = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz"
            .toCharArray();
    private static final BigInteger RADIX = BigInteger.valueOf(BASE62.length);

    // Without a conflict target, a uid collision (uk_offerwall_identities_uid) is also ignored instead of aborting
    // the transaction; the follow-up SELECT then finds no row for the user and the insert is retried.
    private static final String INSERT_SQL = """
            INSERT INTO lottery.offerwall_identities (id, user_id, network_id, external_uid, created_at)
            VALUES (?, ?, ?, ?, ?)
            ON CONFLICT DO NOTHING
            """;
    private static final String SELECT_SQL = """
            SELECT external_uid FROM lottery.offerwall_identities WHERE user_id = ? AND network_id = ?
            """;

    private final JdbcTemplate jdbcTemplate;
    private final Clock clock;
    private final SecureRandom secureRandom = new SecureRandom();

    /** The user's external uid for the network, created on first use. */
    @Transactional
    public String getOrCreate(UUID userId, UUID networkId) {
        List<String> existing = find(userId, networkId);
        if (!existing.isEmpty()) {
            return existing.get(0);
        }
        for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
            jdbcTemplate.update(INSERT_SQL, UUID.randomUUID(), userId, networkId, newExternalUid(),
                    Timestamp.from(Instant.now(clock)));
            List<String> winner = find(userId, networkId);
            if (!winner.isEmpty()) {
                return winner.get(0);
            }
            log.warn("Offerwall uid collision for networkId={}, retrying", networkId);
        }
        throw new OfferwallIdentityConflictException("Could not create an offerwall identity for networkId="
                + networkId);
    }

    private List<String> find(UUID userId, UUID networkId) {
        return jdbcTemplate.queryForList(SELECT_SQL, String.class, userId, networkId);
    }

    String newExternalUid() {
        byte[] bytes = new byte[RANDOM_BYTES];
        secureRandom.nextBytes(bytes);
        return base62(bytes);
    }

    /** Base62 of the unsigned value, left-padded with {@code 0} to {@value #UID_LENGTH} characters. */
    static String base62(byte[] bytes) {
        BigInteger value = new BigInteger(1, bytes);
        StringBuilder out = new StringBuilder(UID_LENGTH);
        while (value.signum() > 0) {
            BigInteger[] divRem = value.divideAndRemainder(RADIX);
            out.append(BASE62[divRem[1].intValue()]);
            value = divRem[0];
        }
        while (out.length() < UID_LENGTH) {
            out.append('0');
        }
        return out.reverse().toString();
    }
}
