package com.game.lottery.service;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.game.lottery.dto.UserUpdateRequest;
import com.game.lottery.enums.VerificationLevel;
import com.game.lottery.exception.InternalInvariantException;
import com.game.lottery.exception.UserNotFoundException;
import com.game.lottery.model.User;
import com.game.lottery.model.UserOnboarding;
import com.game.lottery.model.UserProfile;
import com.game.lottery.repository.UserRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.ArgumentMatchers;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.jupiter.MockitoExtension;
import org.postgresql.util.PSQLException;
import org.postgresql.util.ServerErrorMessage;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.oauth2.jwt.Jwt;

import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
public class UserProvisioningLogicTest {

    private UserProvisioningService userProvisioningService;

    @Mock
    private UserRepository userRepository;

    @Mock
    private org.springframework.context.ApplicationEventPublisher applicationEventPublisher;

    @Mock
    private com.game.lottery.security.ReauthGuard reauthGuard;

    @Mock
    private com.game.lottery.repository.UserProfileRepository userProfileRepository;

    @Mock
    private com.game.lottery.persistence.LockTimeouts lockTimeouts;

    private ListAppender<ILoggingEvent> logs;

    @org.junit.jupiter.api.BeforeEach
    void setUp() {
        userProvisioningService = new UserProvisioningService(userRepository, applicationEventPublisher,
                new com.game.lottery.config.PhoneVerificationProperties(), reauthGuard, userProfileRepository,
                lockTimeouts, org.springframework.transaction.support.TransactionOperations.withoutTransaction());
        logs = new ListAppender<>();
        logs.start();
        ((Logger) LoggerFactory.getLogger(UserProvisioningService.class)).addAppender(logs);
    }

    @AfterEach
    void detachLogs() {
        ((Logger) LoggerFactory.getLogger(UserProvisioningService.class)).detachAppender(logs);
    }

    @Test
    void updateProfile_shouldPromoteToBasic_whenConditionsMet() {
        // Arrange
        UUID userId = UUID.randomUUID();
        User user = new User();
        user.setId(userId);

        UserProfile profile = new UserProfile();
        profile.setVerificationLevel(VerificationLevel.NEW);
        // Setting valid field to simulate existing email (e.g. from Google)
        profile.setEmail("test@test.com");

        UserOnboarding onboarding = new UserOnboarding();
        onboarding.setEmailVerified(true);
        onboarding.setEmailPresent(true);

        user.setProfile(profile);
        user.setChecklist(onboarding);
        profile.setUser(user);
        onboarding.setUser(user);

        when(userRepository.findById(userId)).thenReturn(Optional.of(user));

        UserUpdateRequest request = new UserUpdateRequest();
        request.setFirstName("John");
        request.setLastName("Doe");
        request.setCountry("US");
        // We need fields that satisfy UserOnboarding.syncFromProfile
        // syncFromProfile checks: email, phone, firstName, lastName, country

        // Act
        userProvisioningService.updateProfile(userId, request, null);

        // Assert
        assertEquals("John", profile.getFirstName());
        assertEquals("Doe", profile.getLastName());
        assertEquals(VerificationLevel.BASIC, profile.getVerificationLevel());
    }

    @Test
    void ensureUserExists_shouldReturnExistingUser_whenFound() {
        // Arrange
        String sub = "keycloak-sub-123";

        Jwt jwt = Jwt.withTokenValue("token")
                .header("alg", "none")
                .subject(sub)
                .claim("email", "test@test.com") // Add necessary claims if any
                .build();

        User existingUser = new User();
        existingUser.setId(UUID.randomUUID());
        UserProfile profile = UserProfile.empty(existingUser);
        profile.setEmail("test@test.com"); // Match the token email to avoid update logic triggering more NPEs if any
        existingUser.setProfile(profile);
        existingUser.setChecklist(UserOnboarding.empty(existingUser));
        when(userRepository.findByKeycloakSub(sub)).thenReturn(Optional.of(existingUser));

        // Act
        UUID resultId = userProvisioningService.ensureUserExists(jwt);

        // Assert
        assertEquals(existingUser.getId(), resultId);
        Mockito.verify(userRepository, Mockito.never())
                .save(ArgumentMatchers.any());
    }

    @Test
    void ensureUserExists_shouldCreateNewUser_whenNotFound() {
        // Arrange
        String sub = UUID.randomUUID().toString();

        Jwt jwt = Jwt.withTokenValue("token")
                .header("alg", "none")
                .subject(sub)
                .claim("email", "new@test.com")
                .claim("given_name", "New")
                .claim("family_name", "User")
                .claim("email_verified", true)
                .build();

        when(userRepository.findByKeycloakSub(sub)).thenReturn(Optional.empty());

        // Act
        userProvisioningService.ensureUserExists(jwt);

        // Assert
        ArgumentCaptor<User> userCaptor = ArgumentCaptor.forClass(User.class);
        Mockito.verify(userRepository).save(userCaptor.capture());

        User savedUser = userCaptor.getValue();
        assertEquals(sub, savedUser.getKeycloakSub());
        assertEquals("new@test.com", savedUser.getProfile().getEmail());
    }

    @Test
    void userUpdates_shouldThrowUserNotFound_whenUserMissing() {
        UUID missing = UUID.randomUUID();
        when(userRepository.findById(missing)).thenReturn(Optional.empty());

        assertThrows(UserNotFoundException.class,
                () -> userProvisioningService.updateProfile(missing, new UserUpdateRequest(), null));
        assertThrows(UserNotFoundException.class, () -> userProvisioningService.markPhoneVerified(missing));
        assertThrows(UserNotFoundException.class, () -> userProvisioningService.markPhoneUnverified(missing));
        assertThrows(UserNotFoundException.class,
                () -> userProvisioningService.updateEmailLocal(missing, "new@test.com"));
        assertThrows(UserNotFoundException.class, () -> userProvisioningService.deactivateUser(missing));
    }

    // --- Token sync on a users_by_sub cache miss: local edits win over the (older) token claims ----------------

    @Test
    void ensureUserExists_shouldKeepLocallyEditedNames_whenTokenCarriesOtherNames() {
        String sub = UUID.randomUUID().toString();
        User user = existingUser("me@test.com", true);
        user.getProfile().setFirstName("Local");
        user.getProfile().setLastName("Edited");
        when(userRepository.findByKeycloakSub(sub)).thenReturn(Optional.of(user));

        userProvisioningService.ensureUserExists(token(sub, "me@test.com", true, "Kc", "Name"));

        assertEquals("Local", user.getProfile().getFirstName());
        assertEquals("Edited", user.getProfile().getLastName());
        Mockito.verify(userRepository, Mockito.never()).save(any());
    }

    @Test
    void ensureUserExists_shouldKeepLocalEmailAndItsUnverifiedFlag_whenTokenStillCarriesOldVerifiedEmail() {
        String sub = UUID.randomUUID().toString();
        // updateEmailLocal stored the new address as unverified; the access token still has the old, verified one
        User user = existingUser("new@test.com", false);
        when(userRepository.findByKeycloakSub(sub)).thenReturn(Optional.of(user));

        userProvisioningService.ensureUserExists(token(sub, "old@test.com", true, null, null));

        assertEquals("new@test.com", user.getProfile().getEmail());
        assertFalse(user.getChecklist().isEmailVerified());
        Mockito.verify(userRepository, Mockito.never()).save(any());
    }

    @Test
    void ensureUserExists_shouldTakeOverEmailVerified_whenTokenEmailIsTheStoredEmail() {
        String sub = UUID.randomUUID().toString();
        // The user confirmed the new address in Keycloak: the next token carries it as verified
        User user = existingUser("new@test.com", false);
        when(userRepository.findByKeycloakSub(sub)).thenReturn(Optional.of(user));

        userProvisioningService.ensureUserExists(token(sub, "NEW@test.com", true, null, null));

        assertTrue(user.getChecklist().isEmailVerified());
        Mockito.verify(userRepository).save(user);
    }

    @Test
    void ensureUserExists_shouldFillBlankProfileValuesFromToken_whenTheUserHasNotSetThem() {
        String sub = UUID.randomUUID().toString();
        User user = existingUser(null, false);
        when(userRepository.findByKeycloakSub(sub)).thenReturn(Optional.of(user));

        userProvisioningService.ensureUserExists(token(sub, "kc@test.com", true, "Kc", "Name"));

        assertEquals("kc@test.com", user.getProfile().getEmail());
        assertEquals("Kc", user.getProfile().getFirstName());
        assertEquals("Name", user.getProfile().getLastName());
        assertTrue(user.getChecklist().isEmailVerified());
        assertTrue(user.getChecklist().isEmailPresent());
        assertTrue(user.getChecklist().isFirstNamePresent());
        assertTrue(user.getChecklist().isLastNamePresent());
        Mockito.verify(userRepository).save(user);
    }

    // --- Lost insert race versus a real conflict ---------------------------------------------------------------

    @Test
    void ensureUserExists_shouldUseRowOfConcurrentRequest_whenInsertLosesTheRace() {
        String sub = UUID.randomUUID().toString();
        User winner = existingUser("me@test.com", true);
        winner.setId(UUID.fromString(sub));
        when(userRepository.findByKeycloakSub(sub)).thenReturn(Optional.empty(), Optional.of(winner));
        when(userRepository.save(any())).thenThrow(uniqueViolation("users_pkey"));

        UUID id = userProvisioningService.ensureUserExists(token(sub, "me@test.com", true, null, null));

        assertEquals(winner.getId(), id);
        assertThat(logs.list).anySatisfy(e -> {
            assertThat(e.getLevel()).isEqualTo(Level.INFO);
            assertThat(e.getFormattedMessage()).contains("concurrent request").contains("users_pkey");
        });
    }

    @Test
    void ensureUserExists_shouldThrowDomainExceptionAndLogConflict_whenUniqueViolationIsNotAConcurrentFirstRequest() {
        String sub = UUID.randomUUID().toString();
        // e.g. a row with id = sub but another keycloak_sub: the retry still finds no user for this subject
        when(userRepository.findByKeycloakSub(sub)).thenReturn(Optional.empty());
        when(userRepository.save(any())).thenThrow(uniqueViolation("users_pkey"));

        assertThrows(InternalInvariantException.class,
                () -> userProvisioningService.ensureUserExists(token(sub, "me@test.com", true, null, null)));

        assertThat(logs.list).noneSatisfy(e -> assertThat(e.getFormattedMessage()).contains("concurrent request"));
        assertThat(logs.list).anySatisfy(e -> {
            assertThat(e.getLevel()).isEqualTo(Level.ERROR);
            assertThat(e.getFormattedMessage()).contains("users_pkey");
        });
        Mockito.verify(applicationEventPublisher, Mockito.never()).publishEvent(any());
    }

    private static User existingUser(String email, boolean emailVerified) {
        User user = new User();
        user.setId(UUID.randomUUID());
        UserProfile profile = UserProfile.empty(user);
        profile.setEmail(email);
        user.setProfile(profile);
        UserOnboarding onboarding = UserOnboarding.empty(user);
        onboarding.setEmailVerified(emailVerified);
        onboarding.syncFromProfile(profile);
        user.setChecklist(onboarding);
        return user;
    }

    private static Jwt token(String sub, String email, Boolean emailVerified, String givenName, String familyName) {
        Jwt.Builder builder = Jwt.withTokenValue("token").header("alg", "none").subject(sub).claim("email", email);
        if (emailVerified != null) {
            builder.claim("email_verified", emailVerified);
        }
        if (givenName != null) {
            builder.claim("given_name", givenName);
        }
        if (familyName != null) {
            builder.claim("family_name", familyName);
        }
        return builder.build();
    }

    private static DataIntegrityViolationException uniqueViolation(String constraint) {
        return new DataIntegrityViolationException("duplicate key", new PSQLException(
                new ServerErrorMessage("SERROR\0C23505\0Mduplicate key value\0n" + constraint + "\0")));
    }
}
