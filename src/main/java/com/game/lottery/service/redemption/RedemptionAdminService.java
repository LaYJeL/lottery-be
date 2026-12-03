package com.game.lottery.service.redemption;

import com.game.lottery.config.RedemptionProperties;
import com.game.lottery.dto.admin.AdminRedemptionDto;
import com.game.lottery.dto.admin.ApproveRedemptionRequest;
import com.game.lottery.dto.admin.RejectRedemptionRequest;
import com.game.lottery.enums.AccountStatus;
import com.game.lottery.enums.AdminAuditAction;
import com.game.lottery.enums.RedemptionStatus;
import com.game.lottery.exception.InvalidRedemptionStateException;
import com.game.lottery.exception.InvalidRequestException;
import com.game.lottery.exception.RedemptionNotFoundException;
import com.game.lottery.exception.SelfActionForbiddenException;
import com.game.lottery.exception.UserNotEligibleException;
import com.game.lottery.exception.UserNotFoundException;
import com.game.lottery.mapper.RedemptionMapper;
import com.game.lottery.model.RedemptionRequest;
import com.game.lottery.persistence.LockTimeouts;
import com.game.lottery.repository.RedemptionRequestRepository;
import com.game.lottery.security.CurrentUser;
import com.game.lottery.service.audit.AdminAuditService;
import com.game.lottery.service.ledger.RedemptionLedgerOps;
import com.game.lottery.service.redemption.AdminUserStatsQuery.UserContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Admin side of redemption (spec 8.3, 9.2): the review list (voucher codes masked, user context batch-loaded), the
 * audited full view, approve (L7) and reject (L8). No admin decides their own redemption.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RedemptionAdminService {

    /** Sort properties of the admin list (spec 9.2). */
    public static final Set<String> SORT_WHITELIST = Set.of("createdAt");
    static final String ENTITY_TYPE = "REDEMPTION";
    static final String MASK = "****";
    static final int MASK_VISIBLE_CHARS = 4;
    static final String FULFILL_DESCRIPTION = "Redemption fulfilled";
    static final String REJECT_DESCRIPTION = "Redemption rejected";
    private static final Sort DEFAULT_SORT = Sort.by(Sort.Direction.ASC, "createdAt");
    private static final Sort TIE_BREAKER = Sort.by(Sort.Direction.ASC, "id");

    /** Audit snapshot of a redemption decision; never contains the voucher code (spec 8.3). */
    record RedemptionAuditSnapshot(RedemptionStatus status, UUID userId, UUID optionId, long pointsCost,
            BigDecimal faceValue, String faceCurrency, boolean voucherCodeSet, String fulfillmentReference,
            String rejectionReason, String adminNote, UUID decidedBy, Instant decidedAt) {

        static RedemptionAuditSnapshot of(RedemptionRequest r) {
            return new RedemptionAuditSnapshot(r.getStatus(), r.getUserId(), r.getOption().getId(), r.getPointsCost(),
                    r.getFaceValue(), r.getFaceCurrency(), r.getVoucherCode() != null, r.getFulfillmentReference(),
                    r.getRejectionReason(), r.getAdminNote(), r.getDecidedBy(), r.getDecidedAt());
        }
    }

    private final RedemptionRequestRepository redemptionRepository;
    private final RedemptionLedgerOps ledgerOps;
    private final AdminUserStatsQuery userStatsQuery;
    private final AdminAuditService adminAuditService;
    private final LockTimeouts lockTimeouts;
    private final RedemptionMapper redemptionMapper;
    private final RedemptionProperties properties;
    private final Clock clock;

    /** Redemptions by optional status, voucher codes masked; default {@code createdAt,asc} (oldest first). */
    @Transactional(readOnly = true)
    public Page<AdminRedemptionDto> list(RedemptionStatus status, Pageable pageable) {
        Sort sort = pageable.getSort().isSorted() ? pageable.getSort() : DEFAULT_SORT;
        Pageable effective = PageRequest.of(pageable.getPageNumber(), pageable.getPageSize(), sort.and(TIE_BREAKER));
        Page<RedemptionRequest> page = redemptionRepository.searchForAdmin(status, effective);
        List<UUID> userIds = page.getContent().stream().map(RedemptionRequest::getUserId).distinct().toList();
        Map<UUID, UserContext> users = userStatsQuery.load(userIds, Instant.now(clock));
        return page.map(r -> toDto(r, mask(r.getVoucherCode()), users.get(r.getUserId())));
    }

    /** Full view incl. the voucher code; showing a voucher code is audited as {@code VOUCHER_VIEW}. */
    @Transactional
    public AdminRedemptionDto get(UUID redemptionId) {
        RedemptionRequest redemption = redemptionRepository.findWithOptionById(redemptionId)
                .orElseThrow(() -> notFound(redemptionId));
        if (redemption.getVoucherCode() != null) {
            adminAuditService.record(AdminAuditAction.VOUCHER_VIEW, ENTITY_TYPE, redemption.getId(), null, null, null);
        }
        return toDto(redemption, redemption.getVoucherCode(), context(redemption.getUserId()));
    }

    /**
     * Approve: at least one of voucher code / fulfilment reference; the user must still be {@code ACTIVE} (and phone
     * verified when required), and the L7 builder refuses a user with debt (409 {@code USER_HAS_DEBT}).
     */
    @Transactional
    public AdminRedemptionDto approve(UUID redemptionId, ApproveRedemptionRequest request) {
        String voucherCode = trimToNull(request.voucherCode());
        String reference = trimToNull(request.fulfillmentReference());
        if (voucherCode == null && reference == null) {
            throw new InvalidRequestException("voucherCode or fulfillmentReference is required");
        }
        UUID adminId = CurrentUser.get();
        RedemptionRequest redemption = lockPendingForDecision(redemptionId, adminId);
        UserContext user = context(redemption.getUserId());
        if (user.accountStatus() != AccountStatus.ACTIVE) {
            throw new UserNotEligibleException("The user's account is " + user.accountStatus()
                    + "; reject the redemption instead");
        }
        if (properties.isRequirePhoneVerification() && !user.phoneVerified()) {
            throw new UserNotEligibleException("The user's phone number is not verified; reject the redemption"
                    + " instead");
        }

        RedemptionAuditSnapshot before = RedemptionAuditSnapshot.of(redemption);
        UUID settleTxnId = ledgerOps.fulfill(redemption, FULFILL_DESCRIPTION, adminId);
        redemption.setStatus(RedemptionStatus.APPROVED);
        redemption.setVoucherCode(voucherCode);
        redemption.setFulfillmentReference(reference);
        redemption.setAdminNote(trimToNull(request.adminNote()));
        redemption.setDecidedBy(adminId);
        redemption.setDecidedAt(Instant.now(clock));
        redemption.setSettleTxnId(settleTxnId);
        redemptionRepository.saveAndFlush(redemption);

        // No audit reason: the admin note (up to 1000 chars) is in the after-snapshot; admin_audit_log.reason is 500
        adminAuditService.record(AdminAuditAction.REDEMPTION_APPROVE, ENTITY_TYPE, redemption.getId(), before,
                RedemptionAuditSnapshot.of(redemption), null);
        log.info("redemption approved redemptionId={} userId={} pointsCost={} adminId={}", redemption.getId(),
                redemption.getUserId(), redemption.getPointsCost(), adminId);
        return toDto(redemption, mask(redemption.getVoucherCode()), user);
    }

    /** Reject: releases the reserved points (L8, settling debt first); the reason is shown to the user. */
    @Transactional
    public AdminRedemptionDto reject(UUID redemptionId, RejectRedemptionRequest request) {
        String reason = trimToNull(request.reason());
        if (reason == null) {
            throw new InvalidRequestException("reason is required");
        }
        UUID adminId = CurrentUser.get();
        RedemptionRequest redemption = lockPendingForDecision(redemptionId, adminId);

        RedemptionAuditSnapshot before = RedemptionAuditSnapshot.of(redemption);
        ledgerOps.release(redemption, REJECT_DESCRIPTION, adminId);
        redemption.setStatus(RedemptionStatus.REJECTED);
        redemption.setRejectionReason(reason);
        redemption.setDecidedBy(adminId);
        redemption.setDecidedAt(Instant.now(clock));
        redemptionRepository.saveAndFlush(redemption);

        adminAuditService.record(AdminAuditAction.REDEMPTION_REJECT, ENTITY_TYPE, redemption.getId(), before,
                RedemptionAuditSnapshot.of(redemption), reason);
        log.info("redemption rejected redemptionId={} userId={} pointsCost={} adminId={}", redemption.getId(),
                redemption.getUserId(), redemption.getPointsCost(), adminId);
        return toDto(redemption, mask(redemption.getVoucherCode()), context(redemption.getUserId()));
    }

    /** {@code "****" + last 4 chars} ({@code "****"} if the code has at most 4 chars); {@code null} stays null. */
    static String mask(String voucherCode) {
        if (voucherCode == null) {
            return null;
        }
        return voucherCode.length() <= MASK_VISIBLE_CHARS ? MASK
                : MASK + voucherCode.substring(voucherCode.length() - MASK_VISIBLE_CHARS);
    }

    /** Common start of approve/reject: lock timeout, row lock, no self-decision, {@code PENDING} only. */
    private RedemptionRequest lockPendingForDecision(UUID redemptionId, UUID adminId) {
        lockTimeouts.apply();
        RedemptionRequest redemption = redemptionRepository.findByIdForUpdate(redemptionId)
                .orElseThrow(() -> notFound(redemptionId));
        if (redemption.getUserId().equals(adminId)) {
            throw new SelfActionForbiddenException("Admins cannot decide their own redemptions");
        }
        if (redemption.getStatus() != RedemptionStatus.PENDING) {
            throw new InvalidRedemptionStateException("Only a pending redemption can be decided; status is "
                    + redemption.getStatus());
        }
        return redemption;
    }

    private UserContext context(UUID userId) {
        UserContext user = userStatsQuery.load(List.of(userId), Instant.now(clock)).get(userId);
        if (user == null) {
            throw new UserNotFoundException("User not found: " + userId);
        }
        return user;
    }

    private AdminRedemptionDto toDto(RedemptionRequest redemption, String voucher, UserContext user) {
        if (user == null) {
            // users are never deleted (FK); a missing row means the batch query and the page disagree
            throw new UserNotFoundException("User not found: " + redemption.getUserId());
        }
        return redemptionMapper.toAdminDto(redemption, voucher, user.email(), user.phone(), user.phoneVerified(),
                user.stats());
    }

    private static String trimToNull(String value) {
        return StringUtils.hasText(value) ? value.trim() : null;
    }

    private static RedemptionNotFoundException notFound(UUID id) {
        return new RedemptionNotFoundException("Redemption not found: " + id);
    }
}
