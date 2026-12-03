package com.game.lottery.service.idempotency;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.game.lottery.config.IdempotencyProperties;
import com.game.lottery.enums.IdempotencyStatus;
import com.game.lottery.exception.IdempotencyKeyRequiredException;
import com.game.lottery.exception.IdempotencyKeyReusedException;
import com.game.lottery.exception.IdempotencyRequestInProgressException;
import com.game.lottery.exception.IdempotencyStoreException;
import com.game.lottery.model.IdempotencyKey;
import com.game.lottery.repository.IdempotencyKeyRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/**
 * {@code X-Idempotency-Key} handling (spec 8.1). A key is claimed in its own committed transaction, the business
 * operation and {@link #complete} run in one transaction, and a failed operation releases the claim so the client may
 * retry with the same key. A completed key replays the stored response; a key reused for a different request is 422;
 * a key whose request is still running is 409, unless the claim is older than {@code in-progress-timeout} (the
 * original request crashed after its claim committed), in which case it is reclaimed.
 * <p>
 * A reclaim gives the row a new id (the claim id is the claim's generation): {@link #complete} and {@link #release}
 * match on the id, so an original request that only stalled and finishes later can neither release nor complete the
 * claim its retry now holds.
 */
@Slf4j
@Service
public class IdempotencyService {

    /** Header carrying the key. */
    public static final String HEADER = "X-Idempotency-Key";
    /** Header set on a replayed response. */
    public static final String REPLAYED_HEADER = "X-Idempotent-Replayed";
    static final int MIN_KEY_LENGTH = 8;
    static final int MAX_KEY_LENGTH = 128;
    private static final Pattern KEY_PATTERN = Pattern.compile("^[A-Za-z0-9_-]+$");
    /** One retry covers a row released between the conflicting insert and the read. */
    private static final int CLAIM_ATTEMPTS = 2;

    private static final String DELETE_EXPIRED_KEY_SQL = """
            DELETE FROM lottery.idempotency_keys
            WHERE user_id = ? AND scope = ? AND idem_key = ? AND expires_at < ?
            """;
    private static final String INSERT_SQL = """
            INSERT INTO lottery.idempotency_keys
                (id, user_id, scope, idem_key, request_fingerprint, status, created_at, expires_at)
            VALUES (?, ?, ?, ?, ?, 'IN_PROGRESS', ?, ?)
            ON CONFLICT (user_id, scope, idem_key) DO NOTHING
            """;
    private static final String RECLAIM_SQL = """
            UPDATE lottery.idempotency_keys SET id = ?, created_at = ?, expires_at = ?
            WHERE id = ? AND status = 'IN_PROGRESS' AND created_at < ?
            """;
    private static final String COMPLETE_SQL = """
            UPDATE lottery.idempotency_keys
            SET status = 'COMPLETED', response_status = ?, response_body = ?, response_location = ?
            WHERE id = ? AND status = 'IN_PROGRESS'
            """;
    private static final String RELEASE_SQL =
            "DELETE FROM lottery.idempotency_keys WHERE id = ? AND status = 'IN_PROGRESS'";
    private static final String PURGE_SQL = "DELETE FROM lottery.idempotency_keys WHERE expires_at < ?";

    /** What the business operation returns: HTTP status, body and the {@code Location} to store for a replay. */
    public record Outcome<T>(int status, T body, String location) {
    }

    /** The response to send: a fresh outcome or a replay ({@code replayed = true}). */
    public record IdempotentResponse<T>(int status, T body, String location, boolean replayed) {
    }

    /** Result of {@link #claim}: either proceed with {@code claimId} or replay a stored response. */
    public sealed interface ClaimResult permits Proceed, Replay {
    }

    public record Proceed(UUID claimId) implements ClaimResult {
    }

    public record Replay(int status, String body, String location) implements ClaimResult {
    }

    private final IdempotencyKeyRepository repository;
    private final IdempotencyProperties properties;
    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final TransactionTemplate requiresNew;
    private final TransactionTemplate operationTransaction;

    public IdempotencyService(IdempotencyKeyRepository repository, IdempotencyProperties properties,
            JdbcTemplate jdbcTemplate, ObjectMapper objectMapper, Clock clock,
            PlatformTransactionManager transactionManager) {
        this.repository = repository;
        this.properties = properties;
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        this.clock = clock;
        this.requiresNew = new TransactionTemplate(transactionManager);
        this.requiresNew.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.operationTransaction = new TransactionTemplate(transactionManager);
    }

    /**
     * Runs {@code operation} at most once per {@code (userId, scope, key)}: claim (own transaction), then operation +
     * {@link #complete} in one transaction; on failure the claim is released and the exception rethrown.
     *
     * @param rawKey             header value, validated here (400 {@code IDEMPOTENCY_KEY_REQUIRED})
     * @param canonicalRequest   canonical form of the request; its SHA-256 is the fingerprint
     * @param bodyType           type the stored body is deserialized to on replay
     */
    public <T> IdempotentResponse<T> execute(UUID userId, String scope, String rawKey, String canonicalRequest,
            Class<T> bodyType, Supplier<Outcome<T>> operation) {
        String key = validateKey(rawKey);
        ClaimResult claim = claim(userId, scope, key, fingerprint(canonicalRequest));
        if (claim instanceof Replay replay) {
            log.info("Idempotent replay userId={} scope={}", userId, scope);
            return new IdempotentResponse<>(replay.status(), deserialize(replay.body(), bodyType), replay.location(),
                    true);
        }
        UUID claimId = ((Proceed) claim).claimId();
        try {
            Outcome<T> outcome = operationTransaction.execute(status -> {
                Outcome<T> result = operation.get();
                complete(claimId, result.status(), serialize(result.body()), result.location());
                return result;
            });
            return new IdempotentResponse<>(outcome.status(), outcome.body(), outcome.location(), false);
        } catch (RuntimeException ex) {
            release(claimId);
            throw ex;
        }
    }

    /** Validates the header value: 8–128 characters of {@code [A-Za-z0-9_-]}; missing or invalid → 400. */
    public static String validateKey(String rawKey) {
        if (rawKey == null || rawKey.isBlank()) {
            throw new IdempotencyKeyRequiredException("Header " + HEADER + " is required");
        }
        if (rawKey.length() < MIN_KEY_LENGTH || rawKey.length() > MAX_KEY_LENGTH
                || !KEY_PATTERN.matcher(rawKey).matches()) {
            throw new IdempotencyKeyRequiredException("Header " + HEADER + " must be " + MIN_KEY_LENGTH + "-"
                    + MAX_KEY_LENGTH + " characters of letters, digits, '-' or '_'");
        }
        return rawKey;
    }

    /** Hex SHA-256 of the canonical request. */
    public static String fingerprint(String canonicalRequest) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(canonicalRequest.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            // Every JRE ships SHA-256
            throw new IdempotencyStoreException("SHA-256 unavailable", ex);
        }
    }

    /**
     * Step 1 of spec 8.1, in its own committed transaction: delete the expired row of this key, insert an
     * {@code IN_PROGRESS} claim, or decide from the existing row (422 / replay / 409 / reclaim).
     */
    public ClaimResult claim(UUID userId, String scope, String key, String fingerprint) {
        for (int attempt = 1; attempt <= CLAIM_ATTEMPTS; attempt++) {
            Optional<ClaimResult> result = requiresNew.execute(status -> tryClaim(userId, scope, key, fingerprint));
            if (result != null && result.isPresent()) {
                return result.get();
            }
        }
        throw new IdempotencyRequestInProgressException("A request with this idempotency key is in progress");
    }

    private Optional<ClaimResult> tryClaim(UUID userId, String scope, String key, String fingerprint) {
        Instant now = Instant.now(clock);
        jdbcTemplate.update(DELETE_EXPIRED_KEY_SQL, userId, scope, key, Timestamp.from(now));
        UUID id = UUID.randomUUID();
        int inserted = jdbcTemplate.update(INSERT_SQL, id, userId, scope, key, fingerprint, Timestamp.from(now),
                Timestamp.from(now.plus(properties.getTtl())));
        if (inserted == 1) {
            return Optional.of(new Proceed(id));
        }
        Optional<IdempotencyKey> existing = repository.findByUserIdAndScopeAndIdemKey(userId, scope, key);
        if (existing.isEmpty()) {
            // Released by its request between our insert and this read: try again
            return Optional.empty();
        }
        IdempotencyKey row = existing.get();
        if (!row.getRequestFingerprint().equals(fingerprint)) {
            throw new IdempotencyKeyReusedException("The idempotency key was already used for a different request");
        }
        if (row.getStatus() == IdempotencyStatus.COMPLETED) {
            return Optional.of(new Replay(row.getResponseStatus(), row.getResponseBody(), row.getResponseLocation()));
        }
        Instant staleBefore = now.minus(properties.getInProgressTimeout());
        if (!row.getCreatedAt().isBefore(staleBefore)) {
            throw new IdempotencyRequestInProgressException("A request with this idempotency key is in progress");
        }
        // A new id: the stalled original request still holds the old one and must not touch this claim
        UUID reclaimId = UUID.randomUUID();
        int reclaimed = jdbcTemplate.update(RECLAIM_SQL, reclaimId, Timestamp.from(now),
                Timestamp.from(now.plus(properties.getTtl())), row.getId(), Timestamp.from(staleBefore));
        if (reclaimed != 1) {
            throw new IdempotencyRequestInProgressException("A request with this idempotency key is in progress");
        }
        log.warn("idempotency key reclaimed userId={} scope={} staleClaimId={} claimId={}", userId, scope,
                row.getId(), reclaimId);
        return Optional.of(new Proceed(reclaimId));
    }

    /** Step 2 of spec 8.1: stores the response in the business transaction. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void complete(UUID claimId, int status, String bodyJson, String location) {
        int updated = jdbcTemplate.update(COMPLETE_SQL, status, bodyJson, location, claimId);
        if (updated != 1) {
            // The claim vanished (purged) or was reclaimed by a retry (new id): roll the operation back
            throw new IdempotencyRequestInProgressException("The idempotency claim is no longer held");
        }
    }

    /** Step 3 of spec 8.1: deletes an unfinished claim in its own transaction. Never throws. */
    public void release(UUID claimId) {
        try {
            requiresNew.executeWithoutResult(status -> jdbcTemplate.update(RELEASE_SQL, claimId));
        } catch (RuntimeException ex) {
            // The claim then expires after in-progress-timeout and is reclaimed by a retry
            log.error("Could not release idempotency claim claimId={}", claimId, ex);
        }
    }

    /** Deletes keys with {@code expires_at < now} (cleanup job). Returns the number of deleted rows. */
    @Transactional
    public int purgeExpired(Instant now) {
        int deleted = jdbcTemplate.update(PURGE_SQL, Timestamp.from(now));
        if (deleted > 0) {
            log.info("Purged expired idempotency keys count={}", deleted);
        }
        return deleted;
    }

    private String serialize(Object body) {
        try {
            return body == null ? null : objectMapper.writeValueAsString(body);
        } catch (JsonProcessingException ex) {
            throw new IdempotencyStoreException("Response body cannot be stored for replay", ex);
        }
    }

    private <T> T deserialize(String body, Class<T> type) {
        try {
            return body == null ? null : objectMapper.readValue(body, type);
        } catch (JsonProcessingException ex) {
            throw new IdempotencyStoreException("Stored idempotent response cannot be replayed", ex);
        }
    }
}
