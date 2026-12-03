package com.game.lottery.service.redemption;

import com.game.lottery.config.RedemptionProperties;
import com.game.lottery.dto.redemption.CreateRedemptionRequest;
import com.game.lottery.dto.redemption.RedemptionDto;
import com.game.lottery.enums.AccountStatus;
import com.game.lottery.enums.RedemptionStatus;
import com.game.lottery.exception.AccountRestrictedException;
import com.game.lottery.exception.BelowMinRedemptionException;
import com.game.lottery.exception.InsufficientPointsException;
import com.game.lottery.exception.InvalidRedemptionStateException;
import com.game.lottery.exception.PhoneNotVerifiedException;
import com.game.lottery.exception.ReauthRequiredException;
import com.game.lottery.exception.RedemptionCapExceededException;
import com.game.lottery.exception.RedemptionLimitExceededException;
import com.game.lottery.exception.RedemptionNotEligibleException;
import com.game.lottery.exception.RedemptionNotFoundException;
import com.game.lottery.exception.RedemptionOptionInactiveException;
import com.game.lottery.exception.RedemptionOptionNotFoundException;
import com.game.lottery.mapper.RedemptionMapperImpl;
import com.game.lottery.model.RedemptionOption;
import com.game.lottery.model.RedemptionRequest;
import com.game.lottery.persistence.LockTimeouts;
import com.game.lottery.repository.RedemptionOptionRepository;
import com.game.lottery.repository.RedemptionRequestRepository;
import com.game.lottery.security.ReauthGuard;
import com.game.lottery.service.idempotency.IdempotencyService;
import com.game.lottery.service.idempotency.IdempotencyService.IdempotentResponse;
import com.game.lottery.service.idempotency.IdempotencyService.Outcome;
import com.game.lottery.service.ledger.RedemptionLedgerOps;
import com.game.lottery.service.redemption.RedemptionEligibilityService.Evaluation;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.postgresql.util.PSQLException;
import org.postgresql.util.ServerErrorMessage;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.security.oauth2.jwt.Jwt;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

@ExtendWith(MockitoExtension.class)
class RedemptionServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-02T10:00:00Z");
    private static final String KEY = "3f2c9d0e-1b2a-4c5d-8e9f-0a1b2c3d4e5f";
    private static final UUID RESERVE_TXN = UUID.randomUUID();

    @Mock
    private RedemptionRequestRepository redemptionRepository;
    @Mock
    private RedemptionOptionRepository optionRepository;
    @Mock
    private RedemptionLedgerOps ledgerOps;
    @Mock
    private IdempotencyService idempotencyService;
    @Mock
    private ReauthGuard reauthGuard;
    @Mock
    private LockTimeouts lockTimeouts;
    @Mock
    private NamedParameterJdbcTemplate jdbcTemplate;
    @Mock
    private Jwt jwt;

    private final RedemptionProperties properties = new RedemptionProperties();
    private final UUID userId = UUID.randomUUID();
    private RedemptionEligibilityService eligibilityService;
    private RedemptionService service;
    private RedemptionOption option;

    @BeforeEach
    void setUp() {
        Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
        eligibilityService = spy(new RedemptionEligibilityService(jdbcTemplate, properties, clock));
        service = new RedemptionService(redemptionRepository, optionRepository, eligibilityService, ledgerOps,
                idempotencyService, reauthGuard, lockTimeouts, new RedemptionMapperImpl(), properties, clock);
        option = RedemptionOption.builder().id(UUID.randomUUID()).code("GIFT_CARD_UAH_500").title("500 UAH card")
                .pointsCost(13_000).faceValue(new BigDecimal("500.00")).faceCurrency("UAH").active(true).build();
        lenient().when(optionRepository.findById(option.getId())).thenReturn(Optional.of(option));
        lenient().when(idempotencyService.execute(eq(userId), eq(RedemptionService.SCOPE_CREATE), anyString(),
                anyString(), eq(RedemptionDto.class), any())).thenAnswer(inv -> {
                    Supplier<Outcome<RedemptionDto>> operation = inv.getArgument(5);
                    Outcome<RedemptionDto> outcome = operation.get();
                    return new IdempotentResponse<>(outcome.status(), outcome.body(), outcome.location(), false);
                });
    }

    @Test
    void create_shouldReserveAndReturn201WithLocation_whenEligible() {
        givenEvaluation(eligible());
        givenSaveAssignsId();
        given(ledgerOps.reserve(any(RedemptionRequest.class), eq("500 UAH card"))).willReturn(RESERVE_TXN);

        IdempotentResponse<RedemptionDto> response = service.create(userId, jwt, request(), KEY);

        assertThat(response.status()).isEqualTo(201);
        assertThat(response.location()).isEqualTo("/api/v1/redemptions/" + response.body().id());
        RedemptionDto dto = response.body();
        assertThat(dto.status()).isEqualTo(RedemptionStatus.PENDING);
        assertThat(dto.pointsCost()).isEqualTo(13_000);
        assertThat(dto.faceValue()).isEqualByComparingTo("500.00");
        assertThat(dto.optionCode()).isEqualTo("GIFT_CARD_UAH_500");
        assertThat(dto.voucherCode()).isNull();
        verify(idempotencyService).execute(eq(userId), eq(RedemptionService.SCOPE_CREATE), eq(KEY),
                eq(option.getId().toString()), eq(RedemptionDto.class), any());
        InOrder order = inOrder(lockTimeouts, eligibilityService, redemptionRepository, ledgerOps);
        order.verify(lockTimeouts).apply();
        order.verify(eligibilityService).requireEligible(any(), eq(13_000L));
        order.verify(redemptionRepository).saveAndFlush(any(RedemptionRequest.class));
        order.verify(ledgerOps).reserve(any(RedemptionRequest.class), eq("500 UAH card"));
    }

    @Test
    void create_shouldCheckReauthBeforeClaimingTheKey() {
        willThrow(new ReauthRequiredException()).given(reauthGuard).requireRecentAuth(jwt);

        assertThatThrownBy(() -> service.create(userId, jwt, request(), KEY))
                .isInstanceOf(ReauthRequiredException.class);
        verifyNoInteractions(idempotencyService, optionRepository, ledgerOps);
    }

    @Test
    void create_shouldThrow404And400_forMissingOrInactiveOptionOrBelowMinimum() {
        UUID missing = UUID.randomUUID();
        given(optionRepository.findById(missing)).willReturn(Optional.empty());
        assertThatThrownBy(() -> service.create(userId, jwt, new CreateRedemptionRequest(missing), KEY))
                .isInstanceOf(RedemptionOptionNotFoundException.class);

        option.setActive(false);
        assertThatThrownBy(() -> service.create(userId, jwt, request(), KEY))
                .isInstanceOf(RedemptionOptionInactiveException.class);

        option.setActive(true);
        option.setPointsCost(4_999);
        assertThatThrownBy(() -> service.create(userId, jwt, request(), KEY))
                .isInstanceOf(BelowMinRedemptionException.class);
        verify(redemptionRepository, never()).saveAndFlush(any());
    }

    @Test
    void create_shouldMapEligibilityRulesInOrder_withoutInsertingAnything() {
        givenEvaluation(new Evaluation(AccountStatus.BLOCKED, false, 0, NOW, true, 0, 0, true, 0, 0));
        assertThatThrownBy(() -> service.create(userId, jwt, request(), KEY))
                .isInstanceOf(AccountRestrictedException.class);

        givenEvaluation(new Evaluation(AccountStatus.ACTIVE, false, 0, NOW, true, 0, 0, true, 0, 0));
        assertThatThrownBy(() -> service.create(userId, jwt, request(), KEY))
                .isInstanceOf(PhoneNotVerifiedException.class);

        Instant eligibleFrom = NOW.plusSeconds(86_400);
        givenEvaluation(new Evaluation(AccountStatus.ACTIVE, true, 0, eligibleFrom, true, 0, 0, true, 0, 0));
        assertThatThrownBy(() -> service.create(userId, jwt, request(), KEY))
                .isInstanceOf(RedemptionNotEligibleException.class)
                .hasMessageContaining(eligibleFrom.toString());

        givenEvaluation(new Evaluation(AccountStatus.ACTIVE, true, 0, NOW, false, 10_000, 4_999, true, 0, 0));
        assertThatThrownBy(() -> service.create(userId, jwt, request(), KEY))
                .isInstanceOf(RedemptionNotEligibleException.class);

        givenEvaluation(new Evaluation(AccountStatus.ACTIVE, true, 0, NOW, false, 0, 0, true, 0, 0));
        assertThatThrownBy(() -> service.create(userId, jwt, request(), KEY))
                .isInstanceOf(RedemptionLimitExceededException.class);

        givenEvaluation(new Evaluation(AccountStatus.ACTIVE, true, 0, NOW, false, 0, 0, false, 37_001, 37_001));
        assertThatThrownBy(() -> service.create(userId, jwt, request(), KEY))
                .isInstanceOf(RedemptionCapExceededException.class);

        givenEvaluation(new Evaluation(AccountStatus.ACTIVE, true, 0, NOW, false, 0, 0, false, 0, 87_001));
        assertThatThrownBy(() -> service.create(userId, jwt, request(), KEY))
                .isInstanceOf(RedemptionCapExceededException.class);

        verify(redemptionRepository, never()).saveAndFlush(any());
        verifyNoInteractions(ledgerOps);
    }

    @Test
    void create_shouldPropagateLedgerRefusals_fromLockedBalances() {
        givenEvaluation(eligible());
        givenSaveAssignsId();
        given(ledgerOps.reserve(any(RedemptionRequest.class), anyString()))
                .willThrow(new InsufficientPointsException("Not enough available points"));

        assertThatThrownBy(() -> service.create(userId, jwt, request(), KEY))
                .isInstanceOf(InsufficientPointsException.class);

        given(ledgerOps.reserve(any(RedemptionRequest.class), anyString()))
                .willThrow(new AccountRestrictedException("debt"));
        assertThatThrownBy(() -> service.create(userId, jwt, request(), KEY))
                .isInstanceOf(AccountRestrictedException.class);
    }

    @Test
    void create_shouldThrow409LimitExceeded_whenConcurrentCreateHitsOnePendingIndex() {
        givenEvaluation(eligible());
        given(redemptionRepository.saveAndFlush(any(RedemptionRequest.class))).willThrow(
                new DataIntegrityViolationException("dup", new PSQLException(new ServerErrorMessage(
                        "SERROR\0C23505\0Mdup\0nux_redemptions_one_pending_per_user\0"))));

        assertThatThrownBy(() -> service.create(userId, jwt, request(), KEY))
                .isInstanceOf(RedemptionLimitExceededException.class);
        verifyNoInteractions(ledgerOps);
    }

    @Test
    void create_shouldRethrowOtherIntegrityViolations() {
        givenEvaluation(eligible());
        DataIntegrityViolationException fk = new DataIntegrityViolationException("fk", new PSQLException(
                new ServerErrorMessage("SERROR\0C23503\0Mfk\0nredemption_requests_user_id_fkey\0")));
        given(redemptionRepository.saveAndFlush(any(RedemptionRequest.class))).willThrow(fk);

        assertThatThrownBy(() -> service.create(userId, jwt, request(), KEY)).isSameAs(fk);
    }

    @Test
    void cancel_shouldReleasePointsAndKeepDecidedByNull_whenOwnPending() {
        RedemptionRequest redemption = pending(userId);
        given(redemptionRepository.findByIdForUpdate(redemption.getId())).willReturn(Optional.of(redemption));

        RedemptionDto dto = service.cancel(userId, redemption.getId());

        assertThat(dto.status()).isEqualTo(RedemptionStatus.CANCELLED);
        assertThat(dto.decidedAt()).isEqualTo(NOW);
        assertThat(redemption.getDecidedBy()).isNull();
        InOrder order = inOrder(lockTimeouts, redemptionRepository, ledgerOps);
        order.verify(lockTimeouts).apply();
        order.verify(redemptionRepository).findByIdForUpdate(redemption.getId());
        order.verify(ledgerOps).release(redemption, RedemptionService.CANCEL_DESCRIPTION, userId);
    }

    @Test
    void cancel_shouldThrow404_whenRedemptionBelongsToAnotherUser() {
        RedemptionRequest redemption = pending(UUID.randomUUID());
        given(redemptionRepository.findByIdForUpdate(redemption.getId())).willReturn(Optional.of(redemption));

        assertThatThrownBy(() -> service.cancel(userId, redemption.getId()))
                .isInstanceOf(RedemptionNotFoundException.class);
        verifyNoInteractions(ledgerOps);
    }

    @Test
    void cancel_shouldThrow409_whenNotPending() {
        RedemptionRequest redemption = pending(userId);
        redemption.setStatus(RedemptionStatus.APPROVED);
        given(redemptionRepository.findByIdForUpdate(redemption.getId())).willReturn(Optional.of(redemption));

        assertThatThrownBy(() -> service.cancel(userId, redemption.getId()))
                .isInstanceOf(InvalidRedemptionStateException.class);
        verifyNoInteractions(ledgerOps);
    }

    private void givenEvaluation(Evaluation evaluation) {
        doReturn(evaluation).when(eligibilityService).evaluate(eq(userId), eq(NOW));
    }

    private void givenSaveAssignsId() {
        given(redemptionRepository.saveAndFlush(any(RedemptionRequest.class))).willAnswer(inv -> {
            RedemptionRequest r = inv.getArgument(0);
            if (r.getId() == null) {
                r.setId(UUID.randomUUID());
                r.setCreatedAt(NOW);
            }
            return r;
        });
    }

    private CreateRedemptionRequest request() {
        return new CreateRedemptionRequest(option.getId());
    }

    private RedemptionRequest pending(UUID owner) {
        RedemptionRequest redemption = RedemptionRequest.builder().id(UUID.randomUUID()).userId(owner).option(option)
                .pointsCost(13_000).faceValue(new BigDecimal("500.00")).faceCurrency("UAH")
                .status(RedemptionStatus.PENDING).build();
        redemption.setCreatedAt(NOW.minusSeconds(60));
        return redemption;
    }

    private static Evaluation eligible() {
        return new Evaluation(AccountStatus.ACTIVE, true, 0, NOW.minusSeconds(86_400), false, 20_000, 20_000, false,
                0, 0);
    }
}
