package com.game.lottery.service.idempotency;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.game.lottery.config.IdempotencyProperties;
import com.game.lottery.enums.IdempotencyStatus;
import com.game.lottery.exception.IdempotencyKeyRequiredException;
import com.game.lottery.exception.IdempotencyKeyReusedException;
import com.game.lottery.exception.IdempotencyRequestInProgressException;
import com.game.lottery.exception.InsufficientPointsException;
import com.game.lottery.model.IdempotencyKey;
import com.game.lottery.repository.IdempotencyKeyRepository;
import com.game.lottery.service.idempotency.IdempotencyService.IdempotentResponse;
import com.game.lottery.service.idempotency.IdempotencyService.Outcome;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

/** Lenient: the claim calls {@code JdbcTemplate.update} with several statements; each test stubs only some. */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class IdempotencyServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-02T10:00:00Z");
    private static final String SCOPE = "REDEMPTION_CREATE";
    private static final String KEY = "3f2c9d0e-1b2a-4c5d-8e9f-0a1b2c3d4e5f";
    private static final String REQUEST = "option-1";

    @Mock
    private IdempotencyKeyRepository repository;
    @Mock
    private JdbcTemplate jdbcTemplate;
    @Mock
    private PlatformTransactionManager transactionManager;

    private final IdempotencyProperties properties = new IdempotencyProperties();
    private final ObjectMapper objectMapper = new ObjectMapper().registerModule(new JavaTimeModule());
    private final UUID userId = UUID.randomUUID();
    private IdempotencyService service;

    record Body(String id, long points) {
    }

    @BeforeEach
    void setUp() {
        lenient().when(transactionManager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        service = new IdempotencyService(repository, properties, jdbcTemplate, objectMapper,
                Clock.fixed(NOW, ZoneOffset.UTC), transactionManager);
    }

    @Test
    void execute_shouldRunOperationAndStoreResponse_whenKeyIsNew() {
        givenInsert(1);
        AtomicInteger calls = new AtomicInteger();

        IdempotentResponse<Body> response = service.execute(userId, SCOPE, KEY, REQUEST, Body.class, () -> {
            calls.incrementAndGet();
            return new Outcome<>(201, new Body("r1", 5000), "/api/v1/redemptions/r1");
        });

        assertThat(calls).hasValue(1);
        assertThat(response).isEqualTo(new IdempotentResponse<>(201, new Body("r1", 5000),
                "/api/v1/redemptions/r1", false));
        verify(jdbcTemplate).update(startsWith("DELETE FROM lottery.idempotency_keys\n"), eq(userId), eq(SCOPE),
                eq(KEY), eq(Timestamp.from(NOW)));
        verify(jdbcTemplate).update(startsWith("UPDATE lottery.idempotency_keys\nSET status = 'COMPLETED'"),
                eq(201), eq("{\"id\":\"r1\",\"points\":5000}"), eq("/api/v1/redemptions/r1"), any(UUID.class));
    }

    @Test
    void execute_shouldReplayStoredResponse_whenKeyCompleted() {
        givenInsert(0);
        givenExisting(IdempotencyStatus.COMPLETED, IdempotencyService.fingerprint(REQUEST), NOW.minusSeconds(10));

        IdempotentResponse<Body> response = service.execute(userId, SCOPE, KEY, REQUEST, Body.class,
                () -> { throw new AssertionError("operation must not run on replay"); });

        assertThat(response.replayed()).isTrue();
        assertThat(response.status()).isEqualTo(201);
        assertThat(response.body()).isEqualTo(new Body("r1", 5000));
        assertThat(response.location()).isEqualTo("/api/v1/redemptions/r1");
    }

    @Test
    void execute_shouldThrow422_whenFingerprintDiffers() {
        givenInsert(0);
        givenExisting(IdempotencyStatus.COMPLETED, IdempotencyService.fingerprint("other-option"), NOW);

        assertThatThrownBy(() -> service.execute(userId, SCOPE, KEY, REQUEST, Body.class, this::unexpected))
                .isInstanceOf(IdempotencyKeyReusedException.class);
    }

    @Test
    void execute_shouldThrow409_whenClaimIsFreshAndInProgress() {
        givenInsert(0);
        givenExisting(IdempotencyStatus.IN_PROGRESS, IdempotencyService.fingerprint(REQUEST),
                NOW.minus(Duration.ofSeconds(30)));

        assertThatThrownBy(() -> service.execute(userId, SCOPE, KEY, REQUEST, Body.class, this::unexpected))
                .isInstanceOf(IdempotencyRequestInProgressException.class);
        verify(jdbcTemplate, never()).update(startsWith("UPDATE lottery.idempotency_keys SET id = ?"),
                any(Object[].class));
    }

    @Test
    void execute_shouldReclaimAndRun_whenInProgressClaimIsStale() {
        givenInsert(0);
        IdempotencyKey stale = givenExisting(IdempotencyStatus.IN_PROGRESS, IdempotencyService.fingerprint(REQUEST),
                NOW.minus(Duration.ofMinutes(3)));
        ArgumentCaptor<UUID> reclaimId = ArgumentCaptor.forClass(UUID.class);
        given(jdbcTemplate.update(startsWith("UPDATE lottery.idempotency_keys SET id = ?"), reclaimId.capture(),
                any(Timestamp.class), any(Timestamp.class), eq(stale.getId()),
                eq(Timestamp.from(NOW.minus(Duration.ofMinutes(2)))))).willReturn(1);
        given(jdbcTemplate.update(startsWith("UPDATE lottery.idempotency_keys\nSET status"), eq(201), anyString(),
                eq("/l"), any(UUID.class))).willReturn(1);

        IdempotentResponse<Body> response = service.execute(userId, SCOPE, KEY, REQUEST, Body.class,
                () -> new Outcome<>(201, new Body("r2", 1), "/l"));

        assertThat(response.replayed()).isFalse();
        assertThat(response.body().id()).isEqualTo("r2");
        // the reclaimed claim has a new id, and the operation completes under that id
        assertThat(reclaimId.getValue()).isNotEqualTo(stale.getId());
        verify(jdbcTemplate).update(startsWith("UPDATE lottery.idempotency_keys\nSET status"), eq(201), anyString(),
                eq("/l"), eq(reclaimId.getValue()));
    }

    @Test
    void execute_shouldReleaseOnlyTheReclaimedId_whenReclaimedOperationFails() {
        givenInsert(0);
        IdempotencyKey stale = givenExisting(IdempotencyStatus.IN_PROGRESS, IdempotencyService.fingerprint(REQUEST),
                NOW.minus(Duration.ofMinutes(3)));
        ArgumentCaptor<UUID> reclaimId = ArgumentCaptor.forClass(UUID.class);
        given(jdbcTemplate.update(startsWith("UPDATE lottery.idempotency_keys SET id = ?"), reclaimId.capture(),
                any(Timestamp.class), any(Timestamp.class), eq(stale.getId()), any(Timestamp.class))).willReturn(1);

        assertThatThrownBy(() -> service.execute(userId, SCOPE, KEY, REQUEST, Body.class,
                () -> { throw new InsufficientPointsException("Not enough available points"); }))
                .isInstanceOf(InsufficientPointsException.class);

        verify(jdbcTemplate).update("DELETE FROM lottery.idempotency_keys WHERE id = ? AND status = 'IN_PROGRESS'",
                reclaimId.getValue());
        verify(jdbcTemplate, never()).update("DELETE FROM lottery.idempotency_keys WHERE id = ? AND status ="
                + " 'IN_PROGRESS'", stale.getId());
    }

    @Test
    void execute_shouldThrow409_whenStaleClaimWasReclaimedByAnotherRequest() {
        givenInsert(0);
        givenExisting(IdempotencyStatus.IN_PROGRESS, IdempotencyService.fingerprint(REQUEST),
                NOW.minus(Duration.ofMinutes(3)));

        assertThatThrownBy(() -> service.execute(userId, SCOPE, KEY, REQUEST, Body.class, this::unexpected))
                .isInstanceOf(IdempotencyRequestInProgressException.class);
    }

    @Test
    void execute_shouldReleaseClaimAndRethrow_whenOperationFails() {
        givenInsert(1);

        assertThatThrownBy(() -> service.execute(userId, SCOPE, KEY, REQUEST, Body.class,
                () -> { throw new InsufficientPointsException("Not enough available points"); }))
                .isInstanceOf(InsufficientPointsException.class);

        verify(jdbcTemplate).update(eq("DELETE FROM lottery.idempotency_keys WHERE id = ? AND status = 'IN_PROGRESS'"),
                any(UUID.class));
        verify(jdbcTemplate, never()).update(startsWith("UPDATE lottery.idempotency_keys\nSET status"),
                any(Object[].class));
    }

    @Test
    void execute_shouldDeleteExpiredRowOfTheKey_beforeInserting() {
        givenInsert(1);

        service.execute(userId, SCOPE, KEY, REQUEST, Body.class, () -> new Outcome<>(201, new Body("r", 1), "/l"));

        verify(jdbcTemplate).update(startsWith("DELETE FROM lottery.idempotency_keys\nWHERE user_id = ?"),
                eq(userId), eq(SCOPE), eq(KEY), eq(Timestamp.from(NOW)));
        verify(jdbcTemplate).update(startsWith("INSERT INTO lottery.idempotency_keys"), any(UUID.class), eq(userId),
                eq(SCOPE), eq(KEY), eq(IdempotencyService.fingerprint(REQUEST)), eq(Timestamp.from(NOW)),
                eq(Timestamp.from(NOW.plus(Duration.ofHours(24)))));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = { " ", "short", "has space in it", "bad*chars!", "ключ-идемпотентности" })
    void validateKey_shouldThrow400_whenMissingOrInvalid(String key) {
        assertThatThrownBy(() -> IdempotencyService.validateKey(key))
                .isInstanceOf(IdempotencyKeyRequiredException.class);
    }

    @Test
    void validateKey_shouldAcceptUuidAndBoundaryLengths() {
        assertThat(IdempotencyService.validateKey(KEY)).isEqualTo(KEY);
        assertThat(IdempotencyService.validateKey("a_b-C8d9")).isEqualTo("a_b-C8d9");
        String max = "k".repeat(128);
        assertThat(IdempotencyService.validateKey(max)).isEqualTo(max);
        assertThatThrownBy(() -> IdempotencyService.validateKey(max + "k"))
                .isInstanceOf(IdempotencyKeyRequiredException.class);
    }

    @Test
    void execute_shouldNotTouchDatabase_whenKeyInvalid() {
        assertThatThrownBy(() -> service.execute(userId, SCOPE, "bad key", REQUEST, Body.class, this::unexpected))
                .isInstanceOf(IdempotencyKeyRequiredException.class);
        verifyNoInteractions(jdbcTemplate, repository);
    }

    @Test
    void fingerprint_shouldBeHexSha256() {
        assertThat(IdempotencyService.fingerprint("abc"))
                .isEqualTo("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
    }

    @Test
    void purgeExpired_shouldDeleteRowsExpiredBeforeNow() {
        given(jdbcTemplate.update("DELETE FROM lottery.idempotency_keys WHERE expires_at < ?", Timestamp.from(NOW)))
                .willReturn(3);

        assertThat(service.purgeExpired(NOW)).isEqualTo(3);
    }

    private void givenInsert(int rows) {
        given(jdbcTemplate.update(startsWith("INSERT INTO lottery.idempotency_keys"), any(UUID.class), eq(userId),
                eq(SCOPE), eq(KEY), anyString(), any(Timestamp.class), any(Timestamp.class))).willReturn(rows);
        if (rows == 1) {
            lenient().when(jdbcTemplate.update(startsWith("UPDATE lottery.idempotency_keys\nSET status"), any(),
                    any(), any(), any(UUID.class))).thenReturn(1);
        }
    }

    private IdempotencyKey givenExisting(IdempotencyStatus status, String fingerprint, Instant createdAt) {
        IdempotencyKey row = IdempotencyKey.builder()
                .id(UUID.randomUUID())
                .userId(userId)
                .scope(SCOPE)
                .idemKey(KEY)
                .requestFingerprint(fingerprint)
                .status(status)
                .responseStatus(status == IdempotencyStatus.COMPLETED ? 201 : null)
                .responseBody(status == IdempotencyStatus.COMPLETED ? "{\"id\":\"r1\",\"points\":5000}" : null)
                .responseLocation(status == IdempotencyStatus.COMPLETED ? "/api/v1/redemptions/r1" : null)
                .createdAt(createdAt)
                .expiresAt(createdAt.plus(Duration.ofHours(24)))
                .build();
        given(repository.findByUserIdAndScopeAndIdemKey(userId, SCOPE, KEY)).willReturn(Optional.of(row));
        return row;
    }

    private Outcome<Body> unexpected() {
        throw new AssertionError("operation must not run");
    }
}
