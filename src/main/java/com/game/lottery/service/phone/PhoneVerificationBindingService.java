package com.game.lottery.service.phone;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.game.lottery.config.PhoneVerificationProperties;
import com.game.lottery.dto.admin.AdminPhoneVerificationDto;
import com.game.lottery.enums.AdminAuditAction;
import com.game.lottery.enums.PhoneVerificationMethod;
import com.game.lottery.exception.InvalidRequestException;
import com.game.lottery.exception.PhoneAlreadyInUseException;
import com.game.lottery.exception.SelfActionForbiddenException;
import com.game.lottery.exception.UserNotFoundException;
import com.game.lottery.model.PhoneVerification;
import com.game.lottery.model.User;
import com.game.lottery.model.UserProfile;
import com.game.lottery.persistence.LockTimeouts;
import com.game.lottery.repository.PhoneVerificationRepository;
import com.game.lottery.repository.UserProfileRepository;
import com.game.lottery.repository.UserRepository;
import com.game.lottery.security.CurrentUser;
import com.game.lottery.service.UserProvisioningService;
import com.game.lottery.service.audit.AdminAuditService;
import com.game.lottery.util.PhoneNumbers;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * "One active account per phone number" (spec 4.8 steps 3 and 6). A binding is created on a successful OTP confirm
 * or by an admin override, and is <b>not</b> released when the user changes their phone (that would free the number
 * for a second, debt-evading account); only an admin releases bindings, all of a user's at once.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PhoneVerificationBindingService {

    static final String ENTITY_TYPE_USER = "USER";

    /** Insert that silently skips when the number already has an active binding (partial unique index). */
    private static final String INSERT_BINDING_SQL = """
            INSERT INTO lottery.phone_verifications (id, phone_e164, user_id, method, verified_at, verified_by)
            VALUES (?, ?, ?, ?, ?, ?)
            ON CONFLICT (phone_e164) WHERE released_at IS NULL DO NOTHING
            """;

    private final PhoneVerificationRepository phoneVerificationRepository;
    private final UserRepository userRepository;
    private final UserProfileRepository userProfileRepository;
    private final UserProvisioningService userProvisioningService;
    private final AdminAuditService adminAuditService;
    private final PhoneVerificationProperties properties;
    private final LockTimeouts lockTimeouts;
    private final JdbcTemplate jdbcTemplate;
    private final Clock clock;

    /** Throws {@link PhoneAlreadyInUseException} when another user holds the active binding of the number. */
    @Transactional(readOnly = true)
    public void requireNotBoundToOtherUser(String phoneE164, UUID userId) {
        Optional<PhoneVerification> active = phoneVerificationRepository.findByPhoneE164AndReleasedAtIsNull(phoneE164);
        if (active.isPresent() && !active.get().getUserId().equals(userId)) {
            throw new PhoneAlreadyInUseException("This phone number is already verified by another account");
        }
    }

    /**
     * Binds the number to the user unless the user already holds its active binding (idempotent).
     *
     * @throws PhoneAlreadyInUseException when another user holds the active binding
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void bind(String phoneE164, UUID userId, PhoneVerificationMethod method, UUID verifiedBy) {
        Optional<PhoneVerification> active = phoneVerificationRepository.findByPhoneE164AndReleasedAtIsNull(phoneE164);
        if (active.isPresent()) {
            requireSameUser(active.get(), userId);
            return;
        }
        int inserted = jdbcTemplate.update(INSERT_BINDING_SQL, UUID.randomUUID(), phoneE164, userId, method.name(),
                Timestamp.from(Instant.now(clock)), verifiedBy);
        if (inserted == 0) {
            // A concurrent binding won the race; it may still be our own (double confirm)
            phoneVerificationRepository.findByPhoneE164AndReleasedAtIsNull(phoneE164)
                    .ifPresent(winner -> requireSameUser(winner, userId));
        }
        log.info("Phone binding created userId={} method={} phone={}", userId, method, PhoneNumbers.mask(phoneE164));
    }

    /**
     * Admin override (spec 4.8 step 6): {@code verified = true} binds the user's current profile phone and sets the
     * flag, {@code false} clears the flag and releases <b>all</b> active bindings of the user, including numbers the
     * user no longer has in the profile (otherwise a recycled old number would stay bound with no way to free it).
     * Audited; the after-snapshot lists the released numbers masked.
     */
    @Transactional
    public AdminPhoneVerificationDto overrideByAdmin(UUID targetUserId, boolean verified, String reason) {
        UUID adminId = CurrentUser.get();
        if (targetUserId.equals(adminId)) {
            throw new SelfActionForbiddenException("Admins cannot override their own phone verification");
        }
        lockTimeouts.apply();
        // Lock the profile row first so the phone and flag read below are fresh (serializes with OTP confirm)
        UserProfile profile = userProfileRepository.findByUserIdForUpdate(targetUserId)
                .orElseThrow(() -> new UserNotFoundException("User not found"));
        User user = userRepository.findById(targetUserId)
                .orElseThrow(() -> new UserNotFoundException("User not found"));

        Optional<String> phone = PhoneNumbers.toE164(profile.getPhone(), properties.getLocalTrunkCountryCode());
        String maskedPhone = PhoneNumbers.mask(phone.orElse(profile.getPhone()));
        boolean before = user.getChecklist().isPhoneVerified();

        PhoneVerificationSnapshot after;
        if (verified) {
            String phoneE164 = phone.orElseThrow(
                    () -> new InvalidRequestException("The user has no valid phone number to verify"));
            bind(phoneE164, targetUserId, PhoneVerificationMethod.ADMIN, adminId);
            userProvisioningService.markPhoneVerified(targetUserId);
            after = new PhoneVerificationSnapshot(true, maskedPhone);
        } else {
            List<String> released = releaseAll(targetUserId, adminId);
            userProvisioningService.markPhoneUnverified(targetUserId);
            after = new PhoneVerificationSnapshot(false, maskedPhone, released);
        }

        adminAuditService.record(AdminAuditAction.PHONE_VERIFICATION_OVERRIDE, ENTITY_TYPE_USER, targetUserId,
                new PhoneVerificationSnapshot(before, maskedPhone), after, reason);
        log.info("Phone verification override userId={} verified={} adminId={}", targetUserId, verified, adminId);
        return new AdminPhoneVerificationDto(targetUserId, maskedPhone, verified);
    }

    /** Releases every active binding of the user; returns the released numbers, masked. */
    private List<String> releaseAll(UUID userId, UUID releasedBy) {
        Instant now = Instant.now(clock);
        List<String> released = new ArrayList<>();
        for (PhoneVerification binding : phoneVerificationRepository
                .findByUserIdAndReleasedAtIsNullOrderByVerifiedAtAsc(userId)) {
            binding.setReleasedAt(now);
            binding.setReleasedBy(releasedBy);
            phoneVerificationRepository.save(binding);
            String masked = PhoneNumbers.mask(binding.getPhoneE164());
            released.add(masked);
            log.info("Phone binding released userId={} phone={}", userId, masked);
        }
        return released;
    }

    private static void requireSameUser(PhoneVerification binding, UUID userId) {
        if (!binding.getUserId().equals(userId)) {
            throw new PhoneAlreadyInUseException("This phone number is already verified by another account");
        }
    }

    /**
     * Audit snapshot: flag and masked phone; {@code releasedPhones} (masked, omitted when {@code null}) lists the
     * bindings an override to {@code false} released.
     */
    record PhoneVerificationSnapshot(boolean phoneVerified, String phone,
            @JsonInclude(JsonInclude.Include.NON_NULL) List<String> releasedPhones) {

        PhoneVerificationSnapshot(boolean phoneVerified, String phone) {
            this(phoneVerified, phone, null);
        }
    }
}
