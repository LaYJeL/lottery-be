package com.game.lottery.service.redemption;

import com.game.lottery.config.RedemptionProperties;
import com.game.lottery.dto.redemption.CreateRedemptionRequest;
import com.game.lottery.dto.redemption.RedemptionDto;
import com.game.lottery.enums.RedemptionStatus;
import com.game.lottery.exception.BelowMinRedemptionException;
import com.game.lottery.exception.InvalidRedemptionStateException;
import com.game.lottery.exception.RedemptionLimitExceededException;
import com.game.lottery.exception.RedemptionNotFoundException;
import com.game.lottery.exception.RedemptionOptionInactiveException;
import com.game.lottery.exception.RedemptionOptionNotFoundException;
import com.game.lottery.mapper.RedemptionMapper;
import com.game.lottery.model.RedemptionOption;
import com.game.lottery.model.RedemptionRequest;
import com.game.lottery.persistence.LockTimeouts;
import com.game.lottery.persistence.PgErrors;
import com.game.lottery.repository.RedemptionOptionRepository;
import com.game.lottery.repository.RedemptionRequestRepository;
import com.game.lottery.security.ReauthGuard;
import com.game.lottery.service.idempotency.IdempotencyService;
import com.game.lottery.service.idempotency.IdempotencyService.IdempotentResponse;
import com.game.lottery.service.idempotency.IdempotencyService.Outcome;
import com.game.lottery.service.ledger.RedemptionLedgerOps;
import com.game.lottery.service.redemption.RedemptionEligibilityService.Evaluation;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;

/**
 * User side of redemption (spec 8.2, 8.3): create with {@code X-Idempotency-Key} and recent re-authentication, list,
 * cancel. Creating reserves the points (L6) against locked balances; cancelling releases them (L8). The
 * one-pending-per-user unique index is the backstop against concurrent creates.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RedemptionService {

    /** Idempotency scope of {@code POST /api/v1/redemptions}. */
    public static final String SCOPE_CREATE = "REDEMPTION_CREATE";
    /** Sort properties of the user list (spec 9.2). */
    public static final Set<String> SORT_WHITELIST = Set.of("createdAt");
    static final String LOCATION_PREFIX = "/api/v1/redemptions/";
    static final String CANCEL_DESCRIPTION = "Redemption cancelled";
    static final String CONSTRAINT_ONE_PENDING = "ux_redemptions_one_pending_per_user";
    private static final Sort DEFAULT_SORT = Sort.by(Sort.Direction.DESC, "createdAt");
    private static final Sort TIE_BREAKER = Sort.by(Sort.Direction.ASC, "id");

    private final RedemptionRequestRepository redemptionRepository;
    private final RedemptionOptionRepository optionRepository;
    private final RedemptionEligibilityService eligibilityService;
    private final RedemptionLedgerOps ledgerOps;
    private final IdempotencyService idempotencyService;
    private final ReauthGuard reauthGuard;
    private final LockTimeouts lockTimeouts;
    private final RedemptionMapper redemptionMapper;
    private final RedemptionProperties properties;
    private final Clock clock;

    /**
     * {@code POST /api/v1/redemptions}: re-auth (before the key is claimed, so a stale token never consumes it),
     * idempotency claim, then option / minimum / eligibility checks, insert and L6 in one transaction. Returns 201 with
     * {@code Location}, or the stored response for a completed key.
     */
    public IdempotentResponse<RedemptionDto> create(UUID userId, Jwt jwt, CreateRedemptionRequest request,
            String idempotencyKey) {
        reauthGuard.requireRecentAuth(jwt);
        UUID optionId = request.optionId();
        return idempotencyService.execute(userId, SCOPE_CREATE, idempotencyKey, optionId.toString(),
                RedemptionDto.class, () -> reserve(userId, optionId));
    }

    /** The caller's redemptions; the sort must already be whitelisted (default {@code createdAt,desc}). */
    @Transactional(readOnly = true)
    public Page<RedemptionDto> list(UUID userId, Pageable pageable) {
        Sort sort = pageable.getSort().isSorted() ? pageable.getSort() : DEFAULT_SORT;
        Pageable effective = PageRequest.of(pageable.getPageNumber(), pageable.getPageSize(), sort.and(TIE_BREAKER));
        return redemptionRepository.findUserRedemptions(userId, effective).map(redemptionMapper::toDto);
    }

    /** {@code POST /api/v1/redemptions/{id}/cancel}: own {@code PENDING} redemption only; L8; {@code CANCELLED}. */
    @Transactional
    public RedemptionDto cancel(UUID userId, UUID redemptionId) {
        lockTimeouts.apply();
        RedemptionRequest redemption = redemptionRepository.findByIdForUpdate(redemptionId)
                .filter(r -> r.getUserId().equals(userId))
                .orElseThrow(() -> new RedemptionNotFoundException("Redemption not found: " + redemptionId));
        if (redemption.getStatus() != RedemptionStatus.PENDING) {
            throw new InvalidRedemptionStateException("Only a pending redemption can be cancelled; status is "
                    + redemption.getStatus());
        }
        ledgerOps.release(redemption, CANCEL_DESCRIPTION, userId);
        redemption.setStatus(RedemptionStatus.CANCELLED);
        redemption.setDecidedAt(Instant.now(clock));
        redemptionRepository.saveAndFlush(redemption);
        log.info("redemption cancelled userId={} redemptionId={} pointsCost={}", userId, redemptionId,
                redemption.getPointsCost());
        return redemptionMapper.toDto(redemption);
    }

    /** Steps 2–6 of spec 8.2; runs inside the idempotency operation transaction. */
    private Outcome<RedemptionDto> reserve(UUID userId, UUID optionId) {
        lockTimeouts.apply();
        RedemptionOption option = optionRepository.findById(optionId)
                .orElseThrow(() -> new RedemptionOptionNotFoundException("Redemption option not found: " + optionId));
        if (!option.isActive()) {
            throw new RedemptionOptionInactiveException("This redemption option is not available");
        }
        long cost = option.getPointsCost();
        if (cost < properties.getMinPoints()) {
            throw new BelowMinRedemptionException("The minimum redemption is " + properties.getMinPoints()
                    + " points");
        }
        Evaluation evaluation = eligibilityService.evaluate(userId, Instant.now(clock));
        eligibilityService.requireEligible(evaluation, cost);

        RedemptionRequest redemption = insert(RedemptionRequest.builder()
                .userId(userId)
                .option(option)
                .pointsCost(cost)
                .faceValue(option.getFaceValue())
                .faceCurrency(option.getFaceCurrency())
                .status(RedemptionStatus.PENDING)
                .build());
        MDC.put("redemptionId", redemption.getId().toString());
        try {
            redemption.setReserveTxnId(ledgerOps.reserve(redemption, option.getTitle()));
            redemption = redemptionRepository.saveAndFlush(redemption);
            log.info("redemption requested userId={} redemptionId={} pointsCost={}", userId, redemption.getId(),
                    cost);
        } finally {
            MDC.remove("redemptionId");
        }
        return new Outcome<>(HttpStatus.CREATED.value(), redemptionMapper.toDto(redemption),
                LOCATION_PREFIX + redemption.getId());
    }

    private RedemptionRequest insert(RedemptionRequest redemption) {
        try {
            return redemptionRepository.saveAndFlush(redemption);
        } catch (DataIntegrityViolationException ex) {
            if (PgErrors.isUniqueViolation(ex, CONSTRAINT_ONE_PENDING)) {
                throw new RedemptionLimitExceededException("You already have a pending redemption");
            }
            throw ex;
        }
    }
}
