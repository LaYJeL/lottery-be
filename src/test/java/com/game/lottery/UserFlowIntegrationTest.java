package com.game.lottery;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.game.lottery.dto.UserUpdateRequest;
import com.game.lottery.dto.VerificationConfirmRequest;
import com.game.lottery.enums.AccountStatus;
import com.game.lottery.model.User;
import com.game.lottery.model.UserProfile;
import com.game.lottery.repository.UserRepository;
import com.game.lottery.repository.VerificationCodeRepository;
import com.game.lottery.support.IntegrationTestBase;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;

import java.time.LocalDate;
import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Profile completion plus OTP phone verification promotes a NEW user to BASIC, through the real security filter
 * chain on a Testcontainers database. Runs with the {@code local} profile so the mock SMS sender is active (outside
 * {@code local} sending fails closed, spec 4.8 step 5); the code is read from {@code lottery.verification_codes}, as
 * in local development.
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

    private UUID userId;

    @BeforeEach
    void setUp() {
        userId = UUID.randomUUID();
        User user = User.builder()
                .id(userId)
                .keycloakSub(userId.toString()) // the JWT subject (userJwt) that identifies this user
                .accountStatus(AccountStatus.ACTIVE)
                .authProvider(com.game.lottery.enums.AuthenticationProvider.LOCAL)
                .build();

        UserProfile profile = UserProfile.empty(user);
        profile.setEmail("flowtest@example.com");
        user.setProfile(profile);
        user.setChecklist(com.game.lottery.model.UserOnboarding.empty(user));

        userRepository.save(user);
    }

    @Test
    void fullUserFlow_shouldPromoteToBasic() throws Exception {
        mockMvc.perform(get("/api/v1/users/me").with(userJwt(userId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.verificationLevel").value("NEW"));

        // 2. Fill Profile
        UserUpdateRequest updateRequest = new UserUpdateRequest();
        updateRequest.setFirstName("Alice");
        updateRequest.setLastName("Wonderland");
        updateRequest.setCountry("UK");
        updateRequest.setPhoneNumber("+441234567890");
        updateRequest.setBirthDate(LocalDate.of(1990, 1, 1));

        mockMvc.perform(put("/api/v1/users/me").with(userJwt(userId))
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(updateRequest)))
                .andExpect(status().isOk());

        // 3. Request OTP
        mockMvc.perform(post(SEND_OTP).with(userJwt(userId)))
                .andExpect(status().isOk());

        // 4. Verification: Get code from DB (the mock SMS sender never logs it)
        String code = verificationCodeRepository.findAll().stream()
                .filter(c -> c.getUserId().equals(userId))
                .findFirst()
                .orElseThrow()
                .getCode();

        // 5. Submit OTP
        VerificationConfirmRequest verifyRequest = new VerificationConfirmRequest(code);
        mockMvc.perform(post(CONFIRM_OTP).with(userJwt(userId))
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(verifyRequest)))
                .andExpect(status().isOk());

        // 6. Verify Promotion: Should be BASIC now
        // (Profile Filled + Phone Verified = BASIC)
        mockMvc.perform(get("/api/v1/users/me").with(userJwt(userId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.firstName").value("Alice"))
                .andExpect(jsonPath("$.phoneNumber").value("+441234567890"))
                .andExpect(jsonPath("$.verificationLevel").value("BASIC"));
    }
}
