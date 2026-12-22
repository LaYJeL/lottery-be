package com.game.lottery.service;

import com.game.lottery.config.GameBalanceConfig;
import com.game.lottery.config.PhoneVerificationProperties;
import com.game.lottery.enums.PhoneVerificationMethod;
import com.game.lottery.enums.VerificationType;
import com.game.lottery.exception.FeatureDisabledException;
import com.game.lottery.exception.InvalidRequestException;
import com.game.lottery.exception.InvalidVerificationCodeException;
import com.game.lottery.exception.PhoneCountryNotSupportedException;
import com.game.lottery.exception.RateLimitExceededException;
import com.game.lottery.exception.UserNotFoundException;
import com.game.lottery.model.UserProfile;
import com.game.lottery.model.VerificationCode;
import com.game.lottery.persistence.LockTimeouts;
import com.game.lottery.repository.UserProfileRepository;
import com.game.lottery.repository.VerificationCodeRepository;
import com.game.lottery.service.phone.PhoneVerificationBindingService;
import com.game.lottery.util.PhoneNumbers;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;

/**
 * Phone verification by OTP (spec 4.8). The code is bound to the E.164 number it was sent to, sends are capped
 * durably per user and per number, and a successful confirm binds the number to exactly one account.
 * Never logs the code or an unmasked phone number.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class UserVerificationService {

    private static final Duration HOUR = Duration.ofHours(1);
    private static final Duration DAY = Duration.ofDays(1);
    private static final int CODE_BOUND = 1_000_000;
    private static final String CODE_PLACEHOLDER = "{code}";

    private final VerificationCodeRepository verificationCodeRepository;
    private final UserProfileRepository userProfileRepository;
    private final SmsService smsService;
    private final UserProvisioningService userProvisioningService;
    private final PhoneVerificationBindingService bindingService;
    private final PhoneVerificationProperties properties;
    private final GameBalanceConfig gameBalanceConfig;
    private final LockTimeouts lockTimeouts;
    private final JdbcTemplate jdbcTemplate;
    private final TransactionTemplate transactionTemplate;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();

    /**
     * Sends a new code to the user's current profile phone. The code is committed first and the provider is called
     * outside the transaction (AGENTS.md 3.4/3.16), so no lock or connection waits for it.
     *
     * @throws InvalidRequestException     no or unnormalizable phone (400 VALIDATION_FAILED)
     * @throws PhoneCountryNotSupportedException codes are not sent to this country (400)
     * @throws com.game.lottery.exception.PhoneAlreadyInUseException number bound to another account (409)
     * @throws RateLimitExceededException  durable send cap reached (429 + Retry-After)
     * @throws FeatureDisabledException    no SMS provider (403 FEATURE_DISABLED), checked first: no side effects
     * @throws com.game.lottery.exception.SmsDeliveryException the provider did not accept the SMS (502); the attempt
     *                                     still counts towards the caps
     */
    public void initiatePhoneVerification(UUID userId) {
        if (!smsService.isEnabled()) {
            throw new FeatureDisabledException("sms");
        }
        VerificationCode issued = transactionTemplate.execute(status -> issueCode(userId));
        String phone = issued.getPhoneE164();
        smsService.sendSms(phone, properties.getMessageTemplate().replace(CODE_PLACEHOLDER, issued.getCode()),
                issued.getId().toString());
        log.info("Phone verification code sent userId={} phone={}", userId, PhoneNumbers.mask(phone));
    }

    /** Checks the number and the send caps, supersedes older codes and stores a new one. */
    private VerificationCode issueCode(UUID userId) {
        lockTimeouts.apply();
        // Serializes sends of one user, so the durable caps cannot be raced
        UserProfile profile = userProfileRepository.findByUserIdForUpdate(userId)
                .orElseThrow(() -> new UserNotFoundException("User not found"));
        String phone = PhoneNumbers.toE164(profile.getPhone(), properties.getLocalTrunkCountryCode())
                .orElseThrow(() -> new InvalidRequestException("A valid phone number is required"));
        if (properties.getAllowedCallingCodes().stream().noneMatch(code -> phone.startsWith("+" + code))) {
            log.info("Phone verification refused, country not supported userId={} phone={}", userId,
                    PhoneNumbers.mask(phone));
            throw new PhoneCountryNotSupportedException("Verification codes are not sent to numbers of this country");
        }
        // ... and sends to one number across users
        jdbcTemplate.queryForList("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))", "phone-send:" + phone);

        bindingService.requireNotBoundToOtherUser(phone, userId);
        Instant now = Instant.now(clock);
        LocalDateTime localNow = toLegacyTimestamp(now);
        enforceSendCaps(
                verificationCodeRepository.findCreatedAtByUserSince(userId, VerificationType.PHONE_VERIFY,
                        localNow.minus(DAY)),
                verificationCodeRepository.findCreatedAtByPhoneSince(phone, VerificationType.PHONE_VERIFY,
                        localNow.minus(DAY)),
                localNow, userId);
        enforceTotalSendCap(localNow, userId);

        verificationCodeRepository.consumeOpenCodes(userId, VerificationType.PHONE_VERIFY, now);
        VerificationCode code = VerificationCode.builder()
                .id(UUID.randomUUID())
                .userId(userId)
                .type(VerificationType.PHONE_VERIFY)
                .code(String.format("%06d", random.nextInt(CODE_BOUND)))
                .phoneE164(phone)
                .expiresAt(localNow.plusMinutes(gameBalanceConfig.getVerificationCodeExpiryMinutes()))
                .createdAt(localNow)
                .attempts(0)
                .build();
        verificationCodeRepository.save(code);
        return code;
    }

    /**
     * Confirms the latest open code. Attempt counting and consumption are committed even when the code is rejected
     * ({@code noRollbackFor}), otherwise a wrong guess would not count.
     *
     * @throws InvalidVerificationCodeException wrong / expired / exhausted code, or the profile phone changed since
     *                                          the code was sent (400 VERIFICATION_CODE_INVALID)
     * @throws com.game.lottery.exception.PhoneAlreadyInUseException number bound to another account (409)
     */
    @Transactional(noRollbackFor = InvalidVerificationCodeException.class)
    public void confirmPhoneVerification(UUID userId, String code) {
        lockTimeouts.apply();
        UserProfile profile = userProfileRepository.findByUserIdForUpdate(userId)
                .orElseThrow(() -> new UserNotFoundException("User not found"));
        VerificationCode record = verificationCodeRepository
                .findFirstByUserIdAndTypeAndConsumedAtIsNullOrderByCreatedAtDesc(userId, VerificationType.PHONE_VERIFY)
                .orElseThrow(() -> invalid(userId, "no open code"));

        Instant now = Instant.now(clock);
        if (record.getExpiresAt().isBefore(toLegacyTimestamp(now))) {
            throw invalid(userId, "expired");
        }
        if (record.getAttempts() >= gameBalanceConfig.getMaxVerificationAttempts()) {
            throw invalid(userId, "attempts exhausted");
        }
        String currentPhone = PhoneNumbers.toE164(profile.getPhone(), properties.getLocalTrunkCountryCode())
                .orElse(null);
        if (record.getPhoneE164() == null || !record.getPhoneE164().equals(currentPhone)) {
            // The phone changed after the code was sent: the code can never be used
            record.setConsumedAt(now);
            verificationCodeRepository.save(record);
            throw invalid(userId, "phone changed after sending");
        }
        if (!codeMatches(record.getCode(), code)) {
            record.setAttempts(record.getAttempts() + 1);
            verificationCodeRepository.save(record);
            throw invalid(userId, "wrong code");
        }

        bindingService.bind(currentPhone, userId, PhoneVerificationMethod.OTP, null);
        record.setConsumedAt(now);
        verificationCodeRepository.save(record);
        userProvisioningService.markPhoneVerified(userId);
        log.info("Phone verification successful userId={} phone={}", userId, PhoneNumbers.mask(currentPhone));
    }

    /** Constant-time comparison (like the postback signatures); only a length mismatch returns early. */
    private static boolean codeMatches(String expected, String provided) {
        if (expected == null || provided == null) {
            return false;
        }
        return MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8),
                provided.getBytes(StandardCharsets.UTF_8));
    }

    private void enforceSendCaps(List<LocalDateTime> userSends, List<LocalDateTime> phoneSends,
            LocalDateTime localNow, UUID userId) {
        long retryAfter = Math.max(retryAfterSeconds(userSends, localNow), retryAfterSeconds(phoneSends, localNow));
        if (retryAfter > 0) {
            log.warn("Phone verification send cap reached userId={} retryAfterSeconds={}", userId, retryAfter);
            throw new RateLimitExceededException(retryAfter);
        }
    }

    private void enforceTotalSendCap(LocalDateTime localNow, UUID userId) {
        LocalDateTime since = localNow.minus(DAY);
        if (verificationCodeRepository.countByTypeAndCreatedAtAfter(VerificationType.PHONE_VERIFY, since)
                < properties.getMaxTotalSendsPerDay()) {
            return;
        }
        long retryAfter = verificationCodeRepository
                .findFirstByTypeAndCreatedAtAfterOrderByCreatedAtAsc(VerificationType.PHONE_VERIFY, since)
                .map(oldest -> secondsUntil(oldest.getCreatedAt().plus(DAY), localNow)).orElse(1L);
        log.error("Daily SMS limit of the whole application reached, codes are not sent userId={} limit={} "
                + "retryAfterSeconds={}", userId, properties.getMaxTotalSendsPerDay(), retryAfter);
        throw new RateLimitExceededException(retryAfter);
    }

    /**
     * Seconds until enough sends leave the windows to allow one more (0 = allowed). {@code sends} covers the last
     * 24 h, oldest first.
     */
    private long retryAfterSeconds(List<LocalDateTime> sends, LocalDateTime localNow) {
        long retryAfter = 0;
        List<LocalDateTime> lastHour = sends.stream().filter(t -> t.isAfter(localNow.minus(HOUR))).toList();
        if (lastHour.size() >= properties.getMaxSendsPerHour()) {
            retryAfter = secondsUntil(lastHour.get(0).plus(HOUR), localNow);
        }
        if (sends.size() >= properties.getMaxSendsPerDay()) {
            retryAfter = Math.max(retryAfter, secondsUntil(sends.get(0).plus(DAY), localNow));
        }
        return retryAfter;
    }

    private static long secondsUntil(LocalDateTime when, LocalDateTime localNow) {
        long millis = Duration.between(localNow, when).toMillis();
        return Math.max(1, (millis + 999) / 1000);
    }

    /** {@code verification_codes} timestamps are legacy {@code TIMESTAMP}s in the JVM zone (spec 4.8 step 4). */
    private static LocalDateTime toLegacyTimestamp(Instant instant) {
        return LocalDateTime.ofInstant(instant, ZoneId.systemDefault());
    }

    private static InvalidVerificationCodeException invalid(UUID userId, String reason) {
        log.warn("Invalid phone verification attempt userId={} reason={}", userId, reason);
        return new InvalidVerificationCodeException("Invalid or expired verification code");
    }
}
