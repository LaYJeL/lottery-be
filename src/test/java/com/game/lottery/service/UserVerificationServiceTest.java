package com.game.lottery.service;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.game.lottery.config.GameBalanceConfig;
import com.game.lottery.config.PhoneVerificationProperties;
import com.game.lottery.enums.PhoneVerificationMethod;
import com.game.lottery.enums.VerificationType;
import com.game.lottery.exception.FeatureDisabledException;
import com.game.lottery.exception.InvalidRequestException;
import com.game.lottery.exception.InvalidVerificationCodeException;
import com.game.lottery.exception.PhoneAlreadyInUseException;
import com.game.lottery.exception.PhoneCountryNotSupportedException;
import com.game.lottery.exception.RateLimitExceededException;
import com.game.lottery.model.UserProfile;
import com.game.lottery.model.VerificationCode;
import com.game.lottery.persistence.LockTimeouts;
import com.game.lottery.repository.UserProfileRepository;
import com.game.lottery.repository.VerificationCodeRepository;
import com.game.lottery.service.phone.PhoneVerificationBindingService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionSystemException;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class UserVerificationServiceTest {

    private static final Instant NOW = Instant.parse("2026-06-01T12:00:00Z");
    private static final String RAW_PHONE = "050 123 45 67";
    private static final String PHONE = "+380501234567";

    @Mock
    private VerificationCodeRepository verificationCodeRepository;
    @Mock
    private UserProfileRepository userProfileRepository;
    @Mock
    private SmsService smsService;
    @Mock
    private UserProvisioningService userProvisioningService;
    @Mock
    private PhoneVerificationBindingService bindingService;
    @Mock
    private LockTimeouts lockTimeouts;
    @Mock
    private JdbcTemplate jdbcTemplate;
    @Mock
    private PlatformTransactionManager transactionManager;

    private final UUID userId = UUID.randomUUID();
    private final UserProfile profile = new UserProfile();
    private final GameBalanceConfig gameBalanceConfig = new GameBalanceConfig();
    private UserVerificationService service;
    private ListAppender<ILoggingEvent> logs;

    @BeforeEach
    void setUp() {
        service = new UserVerificationService(verificationCodeRepository, userProfileRepository, smsService,
                userProvisioningService, bindingService, new PhoneVerificationProperties(), gameBalanceConfig,
                lockTimeouts, jdbcTemplate, new TransactionTemplate(transactionManager), Clock.fixed(NOW, ZoneOffset.UTC));
        profile.setPhone(RAW_PHONE);
        when(smsService.isEnabled()).thenReturn(true);
        when(userProfileRepository.findByUserIdForUpdate(userId)).thenReturn(Optional.of(profile));
        when(verificationCodeRepository.findCreatedAtByUserSince(eq(userId), eq(VerificationType.PHONE_VERIFY), any()))
                .thenReturn(List.of());
        when(verificationCodeRepository.findCreatedAtByPhoneSince(eq(PHONE), eq(VerificationType.PHONE_VERIFY), any()))
                .thenReturn(List.of());

        logs = new ListAppender<>();
        logs.start();
        ((Logger) LoggerFactory.getLogger(UserVerificationService.class)).addAppender(logs);
    }

    @AfterEach
    void detachLogs() {
        ((Logger) LoggerFactory.getLogger(UserVerificationService.class)).detachAppender(logs);
    }

    @Test
    void initiatePhoneVerification_shouldStoreNormalizedPhoneAndSupersedeOpenCodes_whenAllowed() {
        service.initiatePhoneVerification(userId);

        ArgumentCaptor<VerificationCode> saved = ArgumentCaptor.forClass(VerificationCode.class);
        verify(verificationCodeRepository).consumeOpenCodes(userId, VerificationType.PHONE_VERIFY, NOW);
        verify(verificationCodeRepository).save(saved.capture());
        VerificationCode code = saved.getValue();
        assertThat(code.getPhoneE164()).isEqualTo(PHONE);
        assertThat(code.getCode()).matches("\\d{6}");
        assertThat(code.getAttempts()).isZero();
        assertThat(code.getExpiresAt()).isEqualTo(local(NOW).plusMinutes(5));
        verify(smsService).sendSms(eq(PHONE), anyString(), anyString());
        verify(verificationCodeRepository, never()).deleteAll();
    }

    @Test
    void initiatePhoneVerification_shouldThrowFeatureDisabledWithoutSideEffects_whenSmsDisabled() {
        when(smsService.isEnabled()).thenReturn(false);
        // Even a capped user gets FEATURE_DISABLED, not 429: the flag is checked before anything else
        when(verificationCodeRepository.findCreatedAtByUserSince(eq(userId), eq(VerificationType.PHONE_VERIFY), any()))
                .thenReturn(IntStream.range(0, 10).mapToObj(i -> local(NOW).minusMinutes(5)).toList());

        assertThatThrownBy(() -> service.initiatePhoneVerification(userId))
                .isInstanceOf(FeatureDisabledException.class);
        verifyNoInteractions(lockTimeouts, userProfileRepository, verificationCodeRepository, bindingService,
                jdbcTemplate);
        verify(smsService, never()).sendSms(anyString(), anyString(), anyString());
    }

    @Test
    void initiatePhoneVerification_shouldSendOnlyAfterCommit_whenCodeStored() {
        service.initiatePhoneVerification(userId);

        InOrder order = inOrder(verificationCodeRepository, transactionManager, smsService);
        order.verify(verificationCodeRepository).save(any(VerificationCode.class));
        order.verify(transactionManager).commit(any());
        order.verify(smsService).sendSms(eq(PHONE), anyString(), anyString());
    }

    @Test
    void initiatePhoneVerification_shouldNotSend_whenCommitFails() {
        doThrow(new TransactionSystemException("connection lost")).when(transactionManager).commit(any());

        assertThatThrownBy(() -> service.initiatePhoneVerification(userId))
                .isInstanceOf(TransactionSystemException.class);
        verify(smsService, never()).sendSms(anyString(), anyString(), anyString());
    }

    @Test
    void initiatePhoneVerification_shouldSendStoredCodeInOneSegmentWithCodeIdAsRequestId_whenAllowed() {
        service.initiatePhoneVerification(userId);

        ArgumentCaptor<VerificationCode> saved = ArgumentCaptor.forClass(VerificationCode.class);
        verify(verificationCodeRepository).save(saved.capture());
        ArgumentCaptor<String> text = ArgumentCaptor.forClass(String.class);
        verify(smsService).sendSms(eq(PHONE), text.capture(), eq(saved.getValue().getId().toString()));
        assertThat(text.getValue()).contains(saved.getValue().getCode()).doesNotContain("{code}")
                .hasSizeLessThanOrEqualTo(70);
    }

    @Test
    void initiatePhoneVerification_shouldRejectWithoutStoringOrSending_whenCountryNotSupported() {
        profile.setPhone("+252 61 1234567");

        assertThatThrownBy(() -> service.initiatePhoneVerification(userId))
                .isInstanceOf(PhoneCountryNotSupportedException.class);
        verifyNoInteractions(verificationCodeRepository);
        verify(smsService, never()).sendSms(anyString(), anyString(), anyString());
    }

    @Test
    void initiatePhoneVerification_shouldNeverLogCodeOrUnmaskedPhone_whenSending() {
        service.initiatePhoneVerification(userId);

        ArgumentCaptor<VerificationCode> saved = ArgumentCaptor.forClass(VerificationCode.class);
        verify(verificationCodeRepository).save(saved.capture());
        String code = saved.getValue().getCode();
        assertThat(logs.list).isNotEmpty();
        assertThat(logs.list).allSatisfy(event -> assertThat(event.getFormattedMessage())
                .doesNotContain(code)
                .doesNotContain(PHONE)
                .doesNotContain("501234567"));
        assertThat(logs.list).anySatisfy(event -> assertThat(event.getFormattedMessage()).contains("+380*****67"));
    }

    @Test
    void initiatePhoneVerification_shouldReject_whenPhoneCannotBeNormalized() {
        profile.setPhone("12");

        assertThatThrownBy(() -> service.initiatePhoneVerification(userId)).isInstanceOf(InvalidRequestException.class);
        verify(smsService, never()).sendSms(anyString(), anyString(), anyString());
    }

    @Test
    void initiatePhoneVerification_shouldReturn409_whenNumberBoundToAnotherUser() {
        doThrow(new PhoneAlreadyInUseException("taken")).when(bindingService).requireNotBoundToOtherUser(PHONE, userId);

        assertThatThrownBy(() -> service.initiatePhoneVerification(userId))
                .isInstanceOf(PhoneAlreadyInUseException.class);
        verify(verificationCodeRepository, never()).save(any());
        verify(smsService, never()).sendSms(anyString(), anyString(), anyString());
    }

    @Test
    void initiatePhoneVerification_shouldReturn429WithRetryAfter_whenHourlyUserCapReached() {
        LocalDateTime now = local(NOW);
        when(verificationCodeRepository.findCreatedAtByUserSince(eq(userId), eq(VerificationType.PHONE_VERIFY), any()))
                .thenReturn(List.of(now.minusMinutes(50), now.minusMinutes(20), now.minusMinutes(5)));

        assertThatThrownBy(() -> service.initiatePhoneVerification(userId))
                .isInstanceOfSatisfying(RateLimitExceededException.class,
                        ex -> assertThat(ex.getRetryAfterSeconds()).isEqualTo(600));
        verify(smsService, never()).sendSms(anyString(), anyString(), anyString());
    }

    @Test
    void initiatePhoneVerification_shouldReturn429_whenHourlyPhoneCapReachedByOtherUsers() {
        LocalDateTime now = local(NOW);
        when(verificationCodeRepository.findCreatedAtByPhoneSince(eq(PHONE), eq(VerificationType.PHONE_VERIFY), any()))
                .thenReturn(List.of(now.minusMinutes(59), now.minusMinutes(30), now.minusMinutes(1)));

        assertThatThrownBy(() -> service.initiatePhoneVerification(userId))
                .isInstanceOfSatisfying(RateLimitExceededException.class,
                        ex -> assertThat(ex.getRetryAfterSeconds()).isEqualTo(60));
    }

    @Test
    void initiatePhoneVerification_shouldReturn429WithoutStoringOrSending_whenTotalDailyCapReached() {
        LocalDateTime now = LocalDateTime.ofInstant(NOW, ZoneId.systemDefault());
        when(verificationCodeRepository.countByTypeAndCreatedAtAfter(VerificationType.PHONE_VERIFY, now.minusDays(1)))
                .thenReturn(499L, 500L);
        when(verificationCodeRepository.findFirstByTypeAndCreatedAtAfterOrderByCreatedAtAsc(
                VerificationType.PHONE_VERIFY, now.minusDays(1)))
                .thenReturn(Optional.of(VerificationCode.builder().createdAt(now.minusHours(23)).build()));

        service.initiatePhoneVerification(userId);
        assertThatThrownBy(() -> service.initiatePhoneVerification(userId))
                .isInstanceOfSatisfying(RateLimitExceededException.class,
                        ex -> assertThat(ex.getRetryAfterSeconds()).isEqualTo(3600));

        verify(verificationCodeRepository).save(any(VerificationCode.class));
        verify(smsService).sendSms(anyString(), anyString(), anyString());
    }

    @Test
    void initiatePhoneVerification_shouldReturn429_whenDailyCapReached() {
        LocalDateTime now = local(NOW);
        List<LocalDateTime> sends = new ArrayList<>(
                IntStream.range(0, 10).mapToObj(i -> now.minusHours(23).plusHours(i * 2L)).toList());
        when(verificationCodeRepository.findCreatedAtByUserSince(eq(userId), eq(VerificationType.PHONE_VERIFY), any()))
                .thenReturn(sends);

        assertThatThrownBy(() -> service.initiatePhoneVerification(userId))
                .isInstanceOfSatisfying(RateLimitExceededException.class,
                        ex -> assertThat(ex.getRetryAfterSeconds()).isEqualTo(3600));
    }

    @Test
    void initiatePhoneVerification_shouldAllow_whenOlderSendsLeftTheHourWindow() {
        LocalDateTime now = local(NOW);
        when(verificationCodeRepository.findCreatedAtByUserSince(eq(userId), eq(VerificationType.PHONE_VERIFY), any()))
                .thenReturn(List.of(now.minusMinutes(90), now.minusMinutes(70), now.minusMinutes(5)));

        service.initiatePhoneVerification(userId);

        verify(smsService).sendSms(eq(PHONE), anyString(), anyString());
    }

    @Test
    void confirmPhoneVerification_shouldBindAndMarkVerified_whenCodeMatches() {
        VerificationCode code = openCode("123456", PHONE);

        service.confirmPhoneVerification(userId, "123456");

        verify(bindingService).bind(PHONE, userId, PhoneVerificationMethod.OTP, null);
        verify(userProvisioningService).markPhoneVerified(userId);
        assertThat(code.getConsumedAt()).isEqualTo(NOW);
    }

    @Test
    void confirmPhoneVerification_shouldRejectAndConsume_whenPhoneChangedAfterSending() {
        VerificationCode code = openCode("123456", PHONE);
        profile.setPhone("+380671112233");

        assertThatThrownBy(() -> service.confirmPhoneVerification(userId, "123456"))
                .isInstanceOf(InvalidVerificationCodeException.class);
        assertThat(code.getConsumedAt()).isEqualTo(NOW);
        verify(verificationCodeRepository).save(code);
        verify(bindingService, never()).bind(any(), any(), any(), any());
        verify(userProvisioningService, never()).markPhoneVerified(any());
    }

    @Test
    void confirmPhoneVerification_shouldCountAttempt_whenCodeHasWrongLengthOrIsNull() {
        VerificationCode code = openCode("123456", PHONE);

        assertThatThrownBy(() -> service.confirmPhoneVerification(userId, "1234567"))
                .isInstanceOf(InvalidVerificationCodeException.class);
        assertThatThrownBy(() -> service.confirmPhoneVerification(userId, null))
                .isInstanceOf(InvalidVerificationCodeException.class);
        assertThat(code.getAttempts()).isEqualTo(2);
        verify(userProvisioningService, never()).markPhoneVerified(any());
    }

    @Test
    void confirmPhoneVerification_shouldCountAttempt_whenCodeIsWrong() {
        VerificationCode code = openCode("123456", PHONE);

        assertThatThrownBy(() -> service.confirmPhoneVerification(userId, "000000"))
                .isInstanceOf(InvalidVerificationCodeException.class);
        assertThat(code.getAttempts()).isEqualTo(1);
        assertThat(code.getConsumedAt()).isNull();
        verify(verificationCodeRepository).save(code);
    }

    @Test
    void confirmPhoneVerification_shouldReject_whenAttemptsExhausted() {
        VerificationCode code = openCode("123456", PHONE);
        code.setAttempts(3);

        assertThatThrownBy(() -> service.confirmPhoneVerification(userId, "123456"))
                .isInstanceOf(InvalidVerificationCodeException.class);
        verify(userProvisioningService, never()).markPhoneVerified(any());
    }

    @Test
    void confirmPhoneVerification_shouldReject_whenCodeExpired() {
        VerificationCode code = openCode("123456", PHONE);
        code.setExpiresAt(local(NOW).minusSeconds(1));

        assertThatThrownBy(() -> service.confirmPhoneVerification(userId, "123456"))
                .isInstanceOf(InvalidVerificationCodeException.class);
        verify(userProvisioningService, never()).markPhoneVerified(any());
    }

    @Test
    void confirmPhoneVerification_shouldReject_whenNoOpenCode() {
        when(verificationCodeRepository.findFirstByUserIdAndTypeAndConsumedAtIsNullOrderByCreatedAtDesc(userId,
                VerificationType.PHONE_VERIFY)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.confirmPhoneVerification(userId, "123456"))
                .isInstanceOf(InvalidVerificationCodeException.class);
    }

    @Test
    void confirmPhoneVerification_shouldReturn409AndNotMarkVerified_whenNumberBoundMeanwhile() {
        VerificationCode code = openCode("123456", PHONE);
        doThrow(new PhoneAlreadyInUseException("taken")).when(bindingService)
                .bind(PHONE, userId, PhoneVerificationMethod.OTP, null);

        assertThatThrownBy(() -> service.confirmPhoneVerification(userId, "123456"))
                .isInstanceOf(PhoneAlreadyInUseException.class);
        assertThat(code.getConsumedAt()).isNull();
        verify(userProvisioningService, never()).markPhoneVerified(any());
    }

    private VerificationCode openCode(String value, String phone) {
        VerificationCode code = VerificationCode.builder()
                .userId(userId)
                .type(VerificationType.PHONE_VERIFY)
                .code(value)
                .phoneE164(phone)
                .createdAt(local(NOW).minusMinutes(1))
                .expiresAt(local(NOW).plusMinutes(4))
                .attempts(0)
                .build();
        when(verificationCodeRepository.findFirstByUserIdAndTypeAndConsumedAtIsNullOrderByCreatedAtDesc(userId,
                VerificationType.PHONE_VERIFY)).thenReturn(Optional.of(code));
        return code;
    }

    private static LocalDateTime local(Instant instant) {
        return LocalDateTime.ofInstant(instant, ZoneId.systemDefault());
    }
}
