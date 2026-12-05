package com.game.lottery.service;

import com.game.lottery.config.PhoneVerificationProperties;
import com.game.lottery.dto.UserUpdateRequest;
import com.game.lottery.exception.InvalidRequestException;
import com.game.lottery.exception.ReauthRequiredException;
import com.game.lottery.model.User;
import com.game.lottery.model.UserOnboarding;
import com.game.lottery.model.UserProfile;
import com.game.lottery.persistence.LockTimeouts;
import com.game.lottery.repository.UserProfileRepository;
import com.game.lottery.repository.UserRepository;
import com.game.lottery.security.ReauthGuard;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.transaction.support.TransactionOperations;

import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Phone and country handling of {@code PUT /api/v1/users/me} (spec 4.8 step 7, 4.9). */
@ExtendWith(MockitoExtension.class)
class UserProfilePhoneUpdateTest {

    @Mock
    private UserRepository userRepository;
    @Mock
    private ApplicationEventPublisher eventPublisher;
    @Mock
    private ReauthGuard reauthGuard;
    @Mock
    private UserProfileRepository userProfileRepository;
    @Mock
    private LockTimeouts lockTimeouts;

    private final UUID userId = UUID.randomUUID();
    private final Jwt jwt = Jwt.withTokenValue("t").header("alg", "none").subject("sub").build();
    private UserProvisioningService service;
    private User user;

    @BeforeEach
    void setUp() {
        service = new UserProvisioningService(userRepository, eventPublisher, new PhoneVerificationProperties(),
                reauthGuard, userProfileRepository, lockTimeouts, TransactionOperations.withoutTransaction());
        user = new User();
        user.setId(userId);
        UserProfile profile = UserProfile.empty(user);
        profile.setPhone("+380501234567");
        user.setProfile(profile);
        UserOnboarding checklist = UserOnboarding.empty(user);
        checklist.setPhoneVerified(true);
        user.setChecklist(checklist);
        when(userRepository.findById(userId)).thenReturn(Optional.of(user));
        lenient().when(userProfileRepository.findByUserIdForUpdate(userId)).thenReturn(Optional.of(profile));
    }

    @Test
    void updateProfile_shouldLockProfileRowBeforeReading_whenPhoneGiven() {
        service.updateProfile(userId, phone("067 111 22 33"), jwt);

        InOrder order = inOrder(lockTimeouts, userProfileRepository, userRepository);
        order.verify(lockTimeouts).apply();
        order.verify(userProfileRepository).findByUserIdForUpdate(userId);
        order.verify(userRepository).findById(userId);
    }

    @Test
    void updateProfile_shouldNotLockProfileRow_whenNoPhoneGiven() {
        UserUpdateRequest request = new UserUpdateRequest();
        request.setFirstName("Ivan");

        service.updateProfile(userId, request, jwt);

        verify(lockTimeouts, never()).apply();
        verify(userProfileRepository, never()).findByUserIdForUpdate(any());
        assertThat(user.getProfile().getFirstName()).isEqualTo("Ivan");
    }

    @Test
    void updateProfile_shouldRequireReauthAndResetVerification_whenPhoneChanges() {
        service.updateProfile(userId, phone("067 111 22 33"), jwt);

        verify(reauthGuard).requireRecentAuth(jwt);
        assertThat(user.getProfile().getPhone()).isEqualTo("+380671112233");
        assertThat(user.getChecklist().isPhoneVerified()).isFalse();
    }

    @Test
    void updateProfile_shouldKeepVerificationWithoutReauth_whenSameNumberInOtherFormat() {
        service.updateProfile(userId, phone("050 123-45-67"), jwt);

        verify(reauthGuard, never()).requireRecentAuth(any());
        assertThat(user.getProfile().getPhone()).isEqualTo("+380501234567");
        assertThat(user.getChecklist().isPhoneVerified()).isTrue();
    }

    @Test
    void updateProfile_shouldReject_whenPhoneCannotBeNormalized() {
        assertThatThrownBy(() -> service.updateProfile(userId, phone("12-34"), jwt))
                .isInstanceOf(InvalidRequestException.class);
        verify(reauthGuard, never()).requireRecentAuth(any());
        assertThat(user.getProfile().getPhone()).isEqualTo("+380501234567");
    }

    @Test
    void updateProfile_shouldNotChangePhone_whenReauthMissing() {
        doThrow(new ReauthRequiredException()).when(reauthGuard).requireRecentAuth(jwt);

        assertThatThrownBy(() -> service.updateProfile(userId, phone("+380671112233"), jwt))
                .isInstanceOf(ReauthRequiredException.class);
        assertThat(user.getProfile().getPhone()).isEqualTo("+380501234567");
        assertThat(user.getChecklist().isPhoneVerified()).isTrue();
    }

    @Test
    void updateProfile_shouldClearPhone_whenBlankAfterReauth() {
        service.updateProfile(userId, phone(" "), jwt);

        verify(reauthGuard).requireRecentAuth(jwt);
        assertThat(user.getProfile().getPhone()).isNull();
        assertThat(user.getChecklist().isPhoneVerified()).isFalse();
    }

    @Test
    void updateProfile_shouldStoreTrimmedCodeOrNull_whenCountryGiven() {
        UserUpdateRequest request = new UserUpdateRequest();
        request.setCountry("UA");
        service.updateProfile(userId, request, jwt);
        assertThat(user.getProfile().getCountry()).isEqualTo("UA");

        request.setCountry("");
        service.updateProfile(userId, request, jwt);
        assertThat(user.getProfile().getCountry()).isNull();
    }

    private static UserUpdateRequest phone(String value) {
        UserUpdateRequest request = new UserUpdateRequest();
        request.setPhoneNumber(value);
        return request;
    }
}
