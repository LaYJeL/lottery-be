package com.game.lottery.service.phone;

import com.fasterxml.jackson.databind.ObjectMapper;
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
import com.game.lottery.model.UserOnboarding;
import com.game.lottery.model.UserProfile;
import com.game.lottery.persistence.LockTimeouts;
import com.game.lottery.repository.PhoneVerificationRepository;
import com.game.lottery.repository.UserProfileRepository;
import com.game.lottery.repository.UserRepository;
import com.game.lottery.security.CurrentUser;
import com.game.lottery.service.UserProvisioningService;
import com.game.lottery.service.audit.AdminAuditService;
import com.game.lottery.service.phone.PhoneVerificationBindingService.PhoneVerificationSnapshot;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class PhoneVerificationBindingServiceTest {

    private static final Instant NOW = Instant.parse("2026-06-01T12:00:00Z");
    private static final String PHONE = "+380501234567";
    private static final String MASKED = "+380*****67";

    @Mock
    private PhoneVerificationRepository phoneVerificationRepository;
    @Mock
    private UserRepository userRepository;
    @Mock
    private UserProfileRepository userProfileRepository;
    @Mock
    private UserProvisioningService userProvisioningService;
    @Mock
    private AdminAuditService adminAuditService;
    @Mock
    private LockTimeouts lockTimeouts;
    @Mock
    private JdbcTemplate jdbcTemplate;

    private final UUID userId = UUID.randomUUID();
    private final UUID otherUserId = UUID.randomUUID();
    private final UUID adminId = UUID.randomUUID();
    private PhoneVerificationBindingService service;

    @BeforeEach
    void setUp() {
        service = new PhoneVerificationBindingService(phoneVerificationRepository, userRepository,
                userProfileRepository, userProvisioningService, adminAuditService, new PhoneVerificationProperties(),
                lockTimeouts, jdbcTemplate, Clock.fixed(NOW, ZoneOffset.UTC));
        when(phoneVerificationRepository.findByPhoneE164AndReleasedAtIsNull(anyString())).thenReturn(Optional.empty());
    }

    @AfterEach
    void clearCurrentUser() {
        CurrentUser.clear();
    }

    @Test
    void requireNotBoundToOtherUser_shouldThrow409_whenAnotherUserHoldsBinding() {
        activeBinding(otherUserId);

        assertThatThrownBy(() -> service.requireNotBoundToOtherUser(PHONE, userId))
                .isInstanceOf(PhoneAlreadyInUseException.class);
    }

    @Test
    void requireNotBoundToOtherUser_shouldPass_whenUnboundOrOwnBinding() {
        assertThatCode(() -> service.requireNotBoundToOtherUser(PHONE, userId)).doesNotThrowAnyException();
        activeBinding(userId);
        assertThatCode(() -> service.requireNotBoundToOtherUser(PHONE, userId)).doesNotThrowAnyException();
    }

    @Test
    void bind_shouldInsertBinding_whenNumberIsFree() {
        when(jdbcTemplate.update(anyString(), any(), eq(PHONE), eq(userId), eq("OTP"), any(), any())).thenReturn(1);

        service.bind(PHONE, userId, PhoneVerificationMethod.OTP, null);

        verify(jdbcTemplate).update(anyString(), any(), eq(PHONE), eq(userId), eq("OTP"), any(), any());
    }

    @Test
    void bind_shouldBeNoOp_whenUserAlreadyHoldsBinding() {
        activeBinding(userId);

        service.bind(PHONE, userId, PhoneVerificationMethod.OTP, null);

        verifyNoInteractions(jdbcTemplate);
    }

    @Test
    void bind_shouldThrow409_whenAnotherUserHoldsBinding() {
        activeBinding(otherUserId);

        assertThatThrownBy(() -> service.bind(PHONE, userId, PhoneVerificationMethod.OTP, null))
                .isInstanceOf(PhoneAlreadyInUseException.class);
        verifyNoInteractions(jdbcTemplate);
    }

    @Test
    void bind_shouldThrow409_whenConcurrentInsertByAnotherUserWins() {
        PhoneVerification winner = binding(otherUserId);
        when(phoneVerificationRepository.findByPhoneE164AndReleasedAtIsNull(PHONE))
                .thenReturn(Optional.empty(), Optional.of(winner));
        when(jdbcTemplate.update(anyString(), any(), any(), any(), any(), any(), any())).thenReturn(0);

        assertThatThrownBy(() -> service.bind(PHONE, userId, PhoneVerificationMethod.OTP, null))
                .isInstanceOf(PhoneAlreadyInUseException.class);
    }

    @Test
    void overrideByAdmin_shouldRejectSelfAction_whenAdminTargetsThemselves() {
        CurrentUser.set(adminId);

        assertThatThrownBy(() -> service.overrideByAdmin(adminId, true, "reason"))
                .isInstanceOf(SelfActionForbiddenException.class);
        verifyNoInteractions(adminAuditService, userProvisioningService);
    }

    @Test
    void overrideByAdmin_shouldThrowNotFound_whenUserMissing() {
        CurrentUser.set(adminId);
        when(userProfileRepository.findByUserIdForUpdate(userId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.overrideByAdmin(userId, true, "reason"))
                .isInstanceOf(UserNotFoundException.class);
    }

    @Test
    void overrideByAdmin_shouldBindMarkVerifiedAndAudit_whenVerifiedTrue() {
        CurrentUser.set(adminId);
        targetUser("0501234567", false);
        when(jdbcTemplate.update(anyString(), any(), any(), any(), any(), any(), any())).thenReturn(1);

        AdminPhoneVerificationDto result = service.overrideByAdmin(userId, true, "support ticket 42");

        assertThat(result).isEqualTo(new AdminPhoneVerificationDto(userId, MASKED, true));
        verify(jdbcTemplate).update(anyString(), any(), eq(PHONE), eq(userId), eq("ADMIN"), any(), eq(adminId));
        verify(userProvisioningService).markPhoneVerified(userId);
        verify(adminAuditService).record(AdminAuditAction.PHONE_VERIFICATION_OVERRIDE, "USER", userId,
                new PhoneVerificationSnapshot(false, MASKED), new PhoneVerificationSnapshot(true, MASKED),
                "support ticket 42");
        verify(lockTimeouts).apply();
    }

    @Test
    void overrideByAdmin_shouldReject_whenVerifyingUserWithoutValidPhone() {
        CurrentUser.set(adminId);
        targetUser(null, false);

        assertThatThrownBy(() -> service.overrideByAdmin(userId, true, "reason"))
                .isInstanceOf(InvalidRequestException.class);
        verify(userProvisioningService, never()).markPhoneVerified(any());
        verifyNoInteractions(adminAuditService);
    }

    @Test
    void overrideByAdmin_shouldReleaseOwnBindingAndClearFlag_whenVerifiedFalse() {
        CurrentUser.set(adminId);
        targetUser(PHONE, true);
        PhoneVerification binding = binding(userId);
        when(phoneVerificationRepository.findByUserIdAndReleasedAtIsNullOrderByVerifiedAtAsc(userId))
                .thenReturn(List.of(binding));

        AdminPhoneVerificationDto result = service.overrideByAdmin(userId, false, "fraud review");

        assertThat(result.phoneVerified()).isFalse();
        assertThat(binding.getReleasedAt()).isEqualTo(NOW);
        assertThat(binding.getReleasedBy()).isEqualTo(adminId);
        verify(phoneVerificationRepository).save(binding);
        verify(userProvisioningService).markPhoneUnverified(userId);
        verify(adminAuditService).record(AdminAuditAction.PHONE_VERIFICATION_OVERRIDE, "USER", userId,
                new PhoneVerificationSnapshot(true, MASKED),
                new PhoneVerificationSnapshot(false, MASKED, List.of(MASKED)), "fraud review");
    }

    @Test
    void overrideByAdmin_shouldReleaseBindingsOfOldNumbersToo_whenVerifiedFalse() {
        CurrentUser.set(adminId);
        targetUser("+380671112233", true);
        PhoneVerification oldNumber = binding(userId);
        PhoneVerification current = binding(userId);
        current.setPhoneE164("+380671112233");
        when(phoneVerificationRepository.findByUserIdAndReleasedAtIsNullOrderByVerifiedAtAsc(userId))
                .thenReturn(List.of(oldNumber, current));

        service.overrideByAdmin(userId, false, "number reassigned");

        assertThat(oldNumber.getReleasedAt()).isEqualTo(NOW);
        assertThat(current.getReleasedAt()).isEqualTo(NOW);
        verify(phoneVerificationRepository).save(oldNumber);
        verify(phoneVerificationRepository).save(current);
        verify(adminAuditService).record(AdminAuditAction.PHONE_VERIFICATION_OVERRIDE, "USER", userId,
                new PhoneVerificationSnapshot(true, "+380*****33"),
                new PhoneVerificationSnapshot(false, "+380*****33", List.of(MASKED, "+380*****33")),
                "number reassigned");
    }

    @Test
    void overrideByAdmin_shouldReleaseBindings_whenVerifiedFalseAndProfileHasNoPhone() {
        CurrentUser.set(adminId);
        targetUser(null, false);
        PhoneVerification binding = binding(userId);
        when(phoneVerificationRepository.findByUserIdAndReleasedAtIsNullOrderByVerifiedAtAsc(userId))
                .thenReturn(List.of(binding));

        service.overrideByAdmin(userId, false, "cleanup");

        assertThat(binding.getReleasedAt()).isEqualTo(NOW);
        verify(userProvisioningService).markPhoneUnverified(userId);
    }

    @Test
    void overrideByAdmin_shouldNotReleaseOtherUsersBinding_whenVerifiedFalse() {
        CurrentUser.set(adminId);
        targetUser(PHONE, true);
        PhoneVerification foreign = activeBinding(otherUserId);
        when(phoneVerificationRepository.findByUserIdAndReleasedAtIsNullOrderByVerifiedAtAsc(userId))
                .thenReturn(List.of());

        service.overrideByAdmin(userId, false, "fraud review");

        assertThat(foreign.getReleasedAt()).isNull();
        verify(phoneVerificationRepository, never()).save(any());
        verify(userProvisioningService).markPhoneUnverified(userId);
        verify(adminAuditService).record(AdminAuditAction.PHONE_VERIFICATION_OVERRIDE, "USER", userId,
                new PhoneVerificationSnapshot(true, MASKED), new PhoneVerificationSnapshot(false, MASKED, List.of()),
                "fraud review");
    }

    @Test
    void snapshot_shouldOmitOnlyReleasedPhones_whenNull() throws Exception {
        ObjectMapper mapper = new ObjectMapper();

        assertThat(mapper.writeValueAsString(new PhoneVerificationSnapshot(true, null)))
                .isEqualTo("{\"phoneVerified\":true,\"phone\":null}");
        assertThat(mapper.writeValueAsString(new PhoneVerificationSnapshot(false, MASKED, List.of(MASKED))))
                .isEqualTo("{\"phoneVerified\":false,\"phone\":\"" + MASKED + "\",\"releasedPhones\":[\""
                        + MASKED + "\"]}");
    }

    private void targetUser(String phone, boolean phoneVerified) {
        UserProfile profile = new UserProfile();
        profile.setPhone(phone);
        UserOnboarding checklist = new UserOnboarding();
        checklist.setPhoneVerified(phoneVerified);
        User user = new User();
        user.setId(userId);
        user.setChecklist(checklist);
        when(userProfileRepository.findByUserIdForUpdate(userId)).thenReturn(Optional.of(profile));
        when(userRepository.findById(userId)).thenReturn(Optional.of(user));
    }

    private PhoneVerification activeBinding(UUID owner) {
        PhoneVerification binding = binding(owner);
        when(phoneVerificationRepository.findByPhoneE164AndReleasedAtIsNull(PHONE)).thenReturn(Optional.of(binding));
        return binding;
    }

    private static PhoneVerification binding(UUID owner) {
        PhoneVerification binding = new PhoneVerification();
        binding.setId(UUID.randomUUID());
        binding.setPhoneE164(PHONE);
        binding.setUserId(owner);
        binding.setMethod(PhoneVerificationMethod.OTP);
        binding.setVerifiedAt(NOW.minusSeconds(3600));
        return binding;
    }
}
