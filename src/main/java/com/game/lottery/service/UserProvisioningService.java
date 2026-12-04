package com.game.lottery.service;

import com.game.lottery.enums.AccountStatus;
import com.game.lottery.enums.AuthenticationProvider;
import com.game.lottery.model.User;
import com.game.lottery.model.UserOnboarding;
import com.game.lottery.model.UserProfile;
import com.game.lottery.persistence.LockTimeouts;
import com.game.lottery.repository.UserProfileRepository;
import com.game.lottery.repository.UserRepository;
import lombok.extern.slf4j.Slf4j;
import com.game.lottery.config.CacheConfig;
import com.game.lottery.config.PhoneVerificationProperties;
import com.game.lottery.dto.UserUpdateRequest;
import com.game.lottery.exception.InvalidRequestException;
import com.game.lottery.exception.UserNotFoundException;
import com.game.lottery.persistence.PgErrors;
import com.game.lottery.security.ReauthGuard;
import com.game.lottery.util.PhoneNumbers;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

import static com.game.lottery.enums.VerificationLevel.*;

@Slf4j
@Service
public class UserProvisioningService {

    private final UserRepository userRepository;
    private final ApplicationEventPublisher eventPublisher;
    private final PhoneVerificationProperties phoneVerificationProperties;
    private final ReauthGuard reauthGuard;
    private final UserProfileRepository userProfileRepository;
    private final LockTimeouts lockTimeouts;
    /** Own transaction for find-or-create, so a lost insert race can be retried after the rollback. */
    private final TransactionOperations provisioningTransaction;

    @Autowired
    public UserProvisioningService(UserRepository userRepository, ApplicationEventPublisher eventPublisher,
            PhoneVerificationProperties phoneVerificationProperties, ReauthGuard reauthGuard,
            UserProfileRepository userProfileRepository, LockTimeouts lockTimeouts,
            PlatformTransactionManager transactionManager) {
        this(userRepository, eventPublisher, phoneVerificationProperties, reauthGuard, userProfileRepository,
                lockTimeouts, requiresNew(transactionManager));
    }

    UserProvisioningService(UserRepository userRepository, ApplicationEventPublisher eventPublisher,
            PhoneVerificationProperties phoneVerificationProperties, ReauthGuard reauthGuard,
            UserProfileRepository userProfileRepository, LockTimeouts lockTimeouts,
            TransactionOperations provisioningTransaction) {
        this.userRepository = userRepository;
        this.eventPublisher = eventPublisher;
        this.phoneVerificationProperties = phoneVerificationProperties;
        this.reauthGuard = reauthGuard;
        this.userProfileRepository = userProfileRepository;
        this.lockTimeouts = lockTimeouts;
        this.provisioningTransaction = provisioningTransaction;
    }

    private static TransactionTemplate requiresNew(PlatformTransactionManager transactionManager) {
        TransactionTemplate template = new TransactionTemplate(transactionManager);
        template.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        return template;
    }

    /**
     * Returns the internal id of the token's user, creating the user on first sight (id = Keycloak {@code sub}).
     * <p>
     * A browser sends several API calls at once right after the first login, and each one provisions the user. The
     * lookup and insert therefore run in their own transaction: when a concurrent request commits the same user first,
     * our insert fails with a unique violation at commit, that transaction is rolled back, and the user committed by
     * the other request is read in a new transaction (before, the duplicate key surfaced as HTTP 500).
     */
    @Cacheable(value = CacheConfig.USERS_BY_SUB_CACHE, key = "#jwt.subject")
    public UUID ensureUserExists(Jwt jwt) {
        String sub = jwt.getSubject();

        UUID userId;
        try {
            userId = provisioningTransaction.execute(status -> findAndSync(jwt, sub)
                    .orElseGet(() -> createUser(jwt, sub)));
        } catch (DataIntegrityViolationException e) {
            if (!PgErrors.UNIQUE_VIOLATION.equals(PgErrors.sqlState(e).orElse(null))) {
                throw e;
            }
            log.info("User {} was provisioned by a concurrent request; using the existing row", sub);
            userId = provisioningTransaction.execute(status -> findAndSync(jwt, sub)
                    .orElseThrow(() -> new IllegalStateException("User creation failed", e)));
        }

        eventPublisher.publishEvent(new com.game.lottery.event.TaskActionEvent(this, userId,
                com.game.lottery.enums.TaskActionType.LOGIN, 1));
        return userId;
    }

    private Optional<UUID> findAndSync(Jwt jwt, String sub) {
        return userRepository.findByKeycloakSub(sub)
                .map(u -> {
                    log.info("User {} found in database", u.getId());
                    syncUserData(u, jwt);
                    return u.getId();
                });
    }

    private void syncUserData(User user, Jwt jwt) {
        boolean changed = false;
        UserProfile profile = user.getProfile();

        String email = jwt.getClaimAsString("email");
        if (email != null && !email.equals(profile.getEmail())) {
            profile.setEmail(email);
            // If email changed, maybe reset verification?
            // Keycloak usually verifies email before issuing token with email_verified=true
            changed = true;
        }

        // Sync email_verified status from Token
        Boolean emailVerified = jwt.getClaimAsBoolean("email_verified");
        if (emailVerified != null && emailVerified != user.getChecklist().isEmailVerified()) {
            user.getChecklist().setEmailVerified(emailVerified);
            changed = true;
        }

        String givenName = jwt.getClaimAsString("given_name");
        if (givenName != null && !givenName.equals(profile.getFirstName())) {
            profile.setFirstName(givenName);
            changed = true;
        }

        String familyName = jwt.getClaimAsString("family_name");
        if (familyName != null && !familyName.equals(profile.getLastName())) {
            profile.setLastName(familyName);
            changed = true;
        }

        if (changed) {
            userRepository.save(user);
            log.info("Synced user data from Keycloak token for user {}", user.getId());
        }
    }

    private UUID createUser(Jwt jwt, String sub) {
        UUID newId = UUID.fromString(sub);

        User user = User.builder()
                .id(newId)
                .keycloakSub(sub)
                .authProvider(resolveProvider(jwt))
                .accountStatus(AccountStatus.ACTIVE)
                .build();

        UserProfile profile = UserProfile.empty(user);
        profile.setEmail(jwt.getClaimAsString("email"));
        profile.setFirstName(jwt.getClaimAsString("given_name"));
        profile.setLastName(jwt.getClaimAsString("family_name"));
        profile.setDisplayName(jwt.getClaimAsString("name"));

        UserOnboarding onboarding = UserOnboarding.empty(user);
        Boolean emailVerified = jwt.getClaimAsBoolean("email_verified");
        onboarding.setEmailVerified(Boolean.TRUE.equals(emailVerified));

        onboarding.syncFromProfile(profile);

        user.setProfile(profile);
        user.setChecklist(onboarding);

        userRepository.save(user);
        log.info("Provisioned new user: {}", newId);
        return newId;
    }

    private AuthenticationProvider resolveProvider(Jwt jwt) {
        Object idp = jwt.getClaims().get("idp"); // Або інше поле, залежно від Keycloak
        if (idp != null && idp.toString().toLowerCase().contains("google")) {
            return AuthenticationProvider.GOOGLE;
        }
        return AuthenticationProvider.LOCAL;
    }

    /**
     * Updates the caller's profile. A phone change is normalized to E.164 (400 VALIDATION_FAILED if impossible),
     * requires a recent login (403 REAUTH_REQUIRED) and resets the verification flag (spec 4.8 steps 1 and 7).
     * {@code country} is an ISO-3166 alpha-2 code (validated by the request); blank clears it (spec 4.9).
     * <p>
     * A request with a phone number locks the profile row before anything is read, like OTP confirm and the admin
     * override do. Without it, a confirm of the old number committing between our read and our flush would leave the
     * flag {@code true}: our {@code phone_verified = false} would equal the stale snapshot and never be written.
     */
    @Transactional
    public void updateProfile(UUID userId, UserUpdateRequest request, Jwt jwt) {
        if (request.getPhoneNumber() != null) {
            lockTimeouts.apply();
            userProfileRepository.findByUserIdForUpdate(userId)
                    .orElseThrow(() -> new UserNotFoundException("User not found"));
        }
        User user = userRepository.findById(userId)
                .orElseThrow(() -> {
                    log.error("Attempt to update profile for non-existent user {}", userId);
                    return new UserNotFoundException("User not found");
                });

        log.info("Updating profile for user {}", userId);

        UserProfile profile = user.getProfile();

        if (request.getFirstName() != null)
            profile.setFirstName(request.getFirstName());
        if (request.getLastName() != null)
            profile.setLastName(request.getLastName());
        if (request.getMiddleName() != null)
            profile.setMiddleName(request.getMiddleName());
        if (request.getPhoneNumber() != null) {
            updatePhone(user, request.getPhoneNumber(), jwt);
        }
        if (request.getCountry() != null)
            profile.setCountry(request.getCountry().isBlank() ? null : request.getCountry().trim());
        if (request.getBirthDate() != null)
            profile.setBirthDate(request.getBirthDate());
        if (request.getDisplayName() != null)
            profile.setDisplayName(request.getDisplayName());
        if (request.getEmailNotifications() != null)
            profile.setEmailNotifications(request.getEmailNotifications());

        user.getChecklist().syncFromProfile(profile);
        checkAndPromoteToBasic(user);

        userRepository.save(user);
    }

    private void updatePhone(User user, String requestedPhone, Jwt jwt) {
        UserProfile profile = user.getProfile();
        String newPhone = null;
        if (!requestedPhone.isBlank()) {
            newPhone = PhoneNumbers.toE164(requestedPhone, phoneVerificationProperties.getLocalTrunkCountryCode())
                    .orElseThrow(() -> new InvalidRequestException("Invalid phone number"));
        }
        String currentPhone = profile.getPhone() == null || profile.getPhone().isBlank() ? null
                : PhoneNumbers.toE164(profile.getPhone(), phoneVerificationProperties.getLocalTrunkCountryCode())
                        .orElse(profile.getPhone());
        if (Objects.equals(newPhone, currentPhone)) {
            if (newPhone != null && !newPhone.equals(profile.getPhone())) {
                // Same number, stored in its normalized form from now on (no verification reset)
                profile.setPhone(newPhone);
            }
            return;
        }
        reauthGuard.requireRecentAuth(jwt);
        profile.setPhone(newPhone);
        user.getChecklist().setPhoneVerified(false);
        log.info("User {} changed phone number. Resetting phone verification status.", user.getId());
    }

    private void checkAndPromoteToBasic(User user) {
        if (user.getProfile().getVerificationLevel() == VERIFIED) {
            return;
        }

        UserOnboarding check = user.getChecklist();
        boolean isProfileFilled = check.isFirstNamePresent() && check.isLastNamePresent() && check.isCountryPresent();

        boolean isContactVerified = check.isEmailVerified() || check.isPhoneVerified();

        if (isProfileFilled && isContactVerified) {
            log.info("Promoting user {} to BASIC verification level", user.getId());
            user.getProfile().setVerificationLevel(BASIC);
        }
    }

    @Transactional
    public void markPhoneVerified(UUID userId) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new UserNotFoundException("User not found"));

        user.getChecklist().setPhoneVerified(true);
        log.info("Phone verified for user {}", userId);
        checkAndPromoteToBasic(user);
        userRepository.save(user);
    }

    /** Clears the phone verification flag (admin override, spec 4.8 step 6). */
    @Transactional
    public void markPhoneUnverified(UUID userId) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new UserNotFoundException("User not found"));

        user.getChecklist().setPhoneVerified(false);
        log.info("Phone verification cleared for user {}", userId);
        userRepository.save(user);
    }

    @Transactional
    public void updateEmailLocal(UUID userId, String newEmail) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new UserNotFoundException("User not found"));

        user.getProfile().setEmail(newEmail);
        user.getChecklist().setEmailVerified(false);
        userRepository.save(user);
        log.info("Updated local email for user {}", userId);
    }

    @Transactional
    public void deactivateUser(UUID userId) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new UserNotFoundException("User not found"));

        user.setAccountStatus(AccountStatus.DELETED);
        userRepository.save(user);
        log.info("User {} marked as DELETED in local database", userId);
    }
}