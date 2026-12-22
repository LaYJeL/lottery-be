package com.game.lottery.integration;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.game.lottery.dto.UserUpdateRequest;
import com.game.lottery.dto.VerificationConfirmRequest;
import com.game.lottery.enums.VerificationLevel;
import com.game.lottery.model.User;
import com.game.lottery.repository.UserRepository;
import com.game.lottery.repository.VerificationCodeRepository;
import com.game.lottery.support.IntegrationTestBase;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;

import java.time.LocalDate;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Registration to BASIC verification through the real security filter chain on a Testcontainers database. Runs with
 * the {@code local} profile so the mock SMS sender is active (outside {@code local} sending fails closed, spec 4.8
 * step 5). Not {@code @Transactional}: every request commits as in production, and each run uses a fresh random user
 * instead of wiping the shared tables.
 */
@ActiveProfiles("local")
class UserFlowIntegrationTest extends IntegrationTestBase {

    private static final String SEND_OTP = "/api/v1/users/me/verification/phone/send";
    private static final String CONFIRM_OTP = "/api/v1/users/me/verification/phone/confirm";

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private VerificationCodeRepository verificationCodeRepository;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    void fullUserFlow_fromRegistrationToBasicVerification() throws Exception {
        UUID userId = UUID.randomUUID();

        // 1. Simulate "Registration" (User created via JWT login effect)
        // We'll manually insert the user as if they just logged in
        createInitialUser(userId);

        // 2. Initial state check: Should be NEW
        User user = loadUser(userId);
        assertThat(user.getProfile().getVerificationLevel()).isEqualTo(VerificationLevel.NEW);
        assertThat(user.getChecklist().isPhoneVerified()).isFalse();

        // 3. Update Profile (Add Phone Number & other fields)
        UserUpdateRequest updateRequest = UserUpdateRequest.builder()
                .firstName("Jane")
                .lastName("Doe")
                .middleName("Marie")
                .phoneNumber("+380501234567")
                .country("US")
                .birthDate(LocalDate.of(1990, 1, 1))
                .build();

        mockMvc.perform(put("/api/v1/users/me").with(userJwt(userId))
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(updateRequest)))
                .andExpect(status().isOk());

        // Verify update
        user = loadUser(userId);
        assertThat(user.getProfile().getPhone()).isEqualTo("+380501234567");
        assertThat(user.getProfile().getVerificationLevel()).isEqualTo(VerificationLevel.NEW); // Still NEW because
                                                                                               // phone not verified

        // 4. Request OTP
        mockMvc.perform(post(SEND_OTP).with(userJwt(userId)))
                .andExpect(status().isOk());

        // 5. Retrieve OTP from DB (Simulating user checking SMS)
        String code = verificationCodeRepository.findAll().stream()
                .filter(c -> c.getUserId().equals(userId))
                .findFirst()
                .orElseThrow()
                .getCode();

        // 6. Verify OTP
        VerificationConfirmRequest verifyRequest = new VerificationConfirmRequest(code);
        mockMvc.perform(post(CONFIRM_OTP).with(userJwt(userId))
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(verifyRequest)))
                .andExpect(status().isOk());

        // 7. Verify Final State: Should be BASIC
        user = loadUser(userId);
        assertThat(user.getChecklist().isPhoneVerified()).isTrue();
        assertThat(user.getProfile().getVerificationLevel()).isEqualTo(VerificationLevel.BASIC);
    }

    /** Profile and checklist are lazy and the test runs without a transaction, so fetch them with the user. */
    private User loadUser(UUID userId) {
        return userRepository.findWithProfileAndChecklistById(userId).orElseThrow();
    }

    private void createInitialUser(UUID userId) {
        // Use UserProvisioningService style logic or manual builder
        // We do manual to save time and rely on DB state
        User user = User.builder()
                .id(userId)
                .keycloakSub(userId.toString()) // the JWT subject (userJwt) that identifies this user
                .accountStatus(com.game.lottery.enums.AccountStatus.ACTIVE)
                .authProvider(com.game.lottery.enums.AuthenticationProvider.LOCAL)
                .build();

        com.game.lottery.model.UserProfile profile = com.game.lottery.model.UserProfile.empty(user);
        profile.setEmail("jane@example.com");

        com.game.lottery.model.UserOnboarding checklist = com.game.lottery.model.UserOnboarding.empty(user);
        checklist.setEmailVerified(false); // Ensure email is NOT verified so we can test phone verification promotion

        user.setProfile(profile);
        user.setChecklist(checklist);

        userRepository.save(user);
    }
}
