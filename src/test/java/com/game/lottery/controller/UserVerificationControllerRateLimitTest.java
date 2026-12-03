package com.game.lottery.controller;

import com.game.lottery.config.RateLimitProperties;
import com.game.lottery.security.ratelimit.PostbackSourceAllowlist;
import com.game.lottery.security.ratelimit.RateLimiterRegistry;
import com.game.lottery.service.UserProvisioningService;
import com.game.lottery.service.UserVerificationService;
import com.game.lottery.support.ControllerSliceTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** {@code @RateLimited("otp-confirm")}: 10 confirms per hour per user (application.yml), the 11th gets 429. */
@ControllerSliceTest(UserVerificationController.class)
@Import({ RateLimiterRegistry.class, RateLimitProperties.class })
@TestPropertySource(properties = "app.rate-limit.enabled=true")
class UserVerificationControllerRateLimitTest {

    private static final int OTP_CONFIRM_CAPACITY = 10;

    @Autowired
    private MockMvc mockMvc;
    @MockBean
    private UserVerificationService userVerificationService;
    @MockBean
    private UserProvisioningService userProvisioningService;
    @MockBean
    private PostbackSourceAllowlist postbackSourceAllowlist;

    private final UUID userId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        given(userProvisioningService.ensureUserExists(any(Jwt.class))).willReturn(userId);
    }

    @Test
    void confirm_shouldReturn429WithRetryAfter_whenOtpConfirmBucketExhausted() throws Exception {
        for (int i = 0; i < OTP_CONFIRM_CAPACITY; i++) {
            mockMvc.perform(confirm()).andExpect(status().isOk());
        }

        mockMvc.perform(confirm())
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists(HttpHeaders.RETRY_AFTER))
                .andExpect(jsonPath("$.error").value("RATE_LIMITED"));
        verify(userVerificationService, times(OTP_CONFIRM_CAPACITY)).confirmPhoneVerification(any(), any());
    }

    @Test
    void send_shouldNotUseInMemoryBucket_whenCalledRepeatedly() throws Exception {
        UUID otherUser = UUID.randomUUID();
        given(userProvisioningService.ensureUserExists(any(Jwt.class))).willReturn(otherUser);
        for (int i = 0; i < OTP_CONFIRM_CAPACITY + 5; i++) {
            mockMvc.perform(post("/api/v1/users/me/verification/phone/send").with(jwt())).andExpect(status().isOk());
        }
    }

    private MockHttpServletRequestBuilder confirm() {
        return post("/api/v1/users/me/verification/phone/confirm")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"code\":\"123456\"}")
                .with(jwt());
    }
}
