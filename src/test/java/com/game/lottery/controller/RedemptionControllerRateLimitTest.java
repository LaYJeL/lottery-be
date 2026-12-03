package com.game.lottery.controller;

import com.game.lottery.config.RateLimitProperties;
import com.game.lottery.config.WebPagingConfig;
import com.game.lottery.security.ratelimit.PostbackSourceAllowlist;
import com.game.lottery.security.ratelimit.RateLimiterRegistry;
import com.game.lottery.service.UserProvisioningService;
import com.game.lottery.service.redemption.RedemptionEligibilityService;
import com.game.lottery.service.redemption.RedemptionOptionService;
import com.game.lottery.service.redemption.RedemptionService;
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

import java.util.List;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * {@code @RateLimited("redemption")} on create and cancel shares one bucket of 10 per minute per user
 * (application.yml); the GET endpoints use the separate {@code read} bucket (spec 10.3).
 */
@ControllerSliceTest(RedemptionController.class)
@Import({ WebPagingConfig.class, RateLimiterRegistry.class, RateLimitProperties.class })
@TestPropertySource(properties = "app.rate-limit.enabled=true")
class RedemptionControllerRateLimitTest {

    private static final int REDEMPTION_CAPACITY = 10;

    @Autowired
    private MockMvc mockMvc;
    @MockBean
    private RedemptionService redemptionService;
    @MockBean
    private RedemptionOptionService optionService;
    @MockBean
    private RedemptionEligibilityService eligibilityService;
    @MockBean
    private UserProvisioningService userProvisioningService;
    @MockBean
    private PostbackSourceAllowlist postbackSourceAllowlist;

    private final UUID userId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        given(userProvisioningService.ensureUserExists(any(Jwt.class))).willReturn(userId);
        given(optionService.listActive()).willReturn(List.of());
    }

    @Test
    void cancelAndCreate_shouldShareRedemptionBucket_andReturn429WithRetryAfter_whenExhausted() throws Exception {
        UUID id = UUID.randomUUID();
        for (int i = 0; i < REDEMPTION_CAPACITY; i++) {
            mockMvc.perform(post("/api/v1/redemptions/{id}/cancel", id).with(jwt())).andExpect(status().isOk());
        }

        mockMvc.perform(post("/api/v1/redemptions").with(jwt()).header("X-Idempotency-Key", "key-0001-abcdef")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"optionId\":\"" + UUID.randomUUID() + "\"}"))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists(HttpHeaders.RETRY_AFTER))
                .andExpect(jsonPath("$.error").value("RATE_LIMITED"));
        verify(redemptionService, times(REDEMPTION_CAPACITY)).cancel(eq(userId), eq(id));
        verify(redemptionService, never()).create(any(), any(), any(), any());

        // the read bucket is independent of the exhausted redemption bucket
        mockMvc.perform(get("/api/v1/redemption-options").with(jwt())).andExpect(status().isOk());
    }
}
