package com.game.lottery.controller;

import com.game.lottery.config.ClockConfig;
import com.game.lottery.config.IdempotencyProperties;
import com.game.lottery.config.RedemptionProperties;
import com.game.lottery.config.SecurityProperties;
import com.game.lottery.mapper.RedemptionMapper;
import com.game.lottery.persistence.LockTimeouts;
import com.game.lottery.repository.IdempotencyKeyRepository;
import com.game.lottery.repository.RedemptionOptionRepository;
import com.game.lottery.repository.RedemptionRequestRepository;
import com.game.lottery.security.ReauthGuard;
import com.game.lottery.service.UserProvisioningService;
import com.game.lottery.service.idempotency.IdempotencyService;
import com.game.lottery.service.ledger.RedemptionLedgerOps;
import com.game.lottery.service.redemption.RedemptionEligibilityService;
import com.game.lottery.service.redemption.RedemptionOptionService;
import com.game.lottery.service.redemption.RedemptionService;
import com.game.lottery.support.ControllerSliceTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.PlatformTransactionManager;

import java.time.Instant;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Spec 12.2 guards of {@code POST /api/v1/redemptions} with the real {@link RedemptionService}, {@link ReauthGuard}
 * and {@link IdempotencyService} (persistence mocked): re-auth is checked first and a stale or missing
 * {@code auth_time} never touches the idempotency store; a missing or malformed key is rejected before any claim.
 */
@ControllerSliceTest(RedemptionController.class)
@Import({ RedemptionService.class, ReauthGuard.class, SecurityProperties.class, ClockConfig.class,
        IdempotencyService.class, IdempotencyProperties.class, RedemptionProperties.class })
class RedemptionControllerGuardTest {

    private static final String KEY = "guard-test-key-0001";
    private static final long REAUTH_MAX_AGE_SECONDS = 5 * 60;

    @Autowired
    private MockMvc mockMvc;
    @MockBean
    private UserProvisioningService userProvisioningService;
    @MockBean
    private RedemptionOptionService optionService;
    @MockBean
    private RedemptionEligibilityService eligibilityService;
    @MockBean
    private RedemptionRequestRepository redemptionRepository;
    @MockBean
    private RedemptionOptionRepository optionRepository;
    @MockBean
    private RedemptionLedgerOps ledgerOps;
    @MockBean
    private LockTimeouts lockTimeouts;
    @MockBean
    private RedemptionMapper redemptionMapper;
    @MockBean
    private IdempotencyKeyRepository idempotencyKeyRepository;
    @MockBean
    private JdbcTemplate jdbcTemplate;
    @MockBean
    private PlatformTransactionManager transactionManager;

    @BeforeEach
    void setUp() {
        given(userProvisioningService.ensureUserExists(any(Jwt.class))).willReturn(UUID.randomUUID());
    }

    @Test
    void create_shouldReturn403ReauthRequired_whenAuthTimeIsOlderThanFiveMinutes() throws Exception {
        long stale = Instant.now().getEpochSecond() - REAUTH_MAX_AGE_SECONDS - 60;

        mockMvc.perform(create(KEY).with(user(j -> j.claim("auth_time", stale))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("REAUTH_REQUIRED"));
        verifyNoPersistence();
    }

    @Test
    void create_shouldReturn403ReauthRequired_whenAuthTimeIsMissing() throws Exception {
        mockMvc.perform(create(KEY).with(user(j -> j.claim("scope", "openid"))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("REAUTH_REQUIRED"));
        verifyNoPersistence();
    }

    @Test
    void create_shouldReturn403ReauthRequired_beforeValidatingTheKey() throws Exception {
        long stale = Instant.now().getEpochSecond() - REAUTH_MAX_AGE_SECONDS - 60;

        mockMvc.perform(create(null).with(user(j -> j.claim("auth_time", stale))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("REAUTH_REQUIRED"));
        verifyNoPersistence();
    }

    @Test
    void create_shouldReturn400IdempotencyKeyRequired_whenHeaderMissingOrMalformed() throws Exception {
        long fresh = Instant.now().getEpochSecond();

        mockMvc.perform(create(null).with(user(j -> j.claim("auth_time", fresh))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("IDEMPOTENCY_KEY_REQUIRED"));
        mockMvc.perform(create("short").with(user(j -> j.claim("auth_time", fresh))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("IDEMPOTENCY_KEY_REQUIRED"));
        mockMvc.perform(create("has spaces in it").with(user(j -> j.claim("auth_time", fresh))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("IDEMPOTENCY_KEY_REQUIRED"));
        mockMvc.perform(create("k".repeat(129)).with(user(j -> j.claim("auth_time", fresh))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("IDEMPOTENCY_KEY_REQUIRED"));
        verifyNoPersistence();
    }

    private void verifyNoPersistence() {
        verifyNoInteractions(jdbcTemplate, idempotencyKeyRepository, transactionManager, redemptionRepository,
                optionRepository, ledgerOps, eligibilityService);
    }

    private static MockHttpServletRequestBuilder create(String key) {
        MockHttpServletRequestBuilder builder = post("/api/v1/redemptions").contentType(MediaType.APPLICATION_JSON)
                .content("{\"optionId\":\"" + UUID.randomUUID() + "\"}");
        return key == null ? builder : builder.header(IdempotencyService.HEADER, key);
    }

    private static RequestPostProcessor user(java.util.function.Consumer<Jwt.Builder> claims) {
        return jwt().jwt(j -> {
            j.subject(UUID.randomUUID().toString());
            claims.accept(j);
        }).authorities(new SimpleGrantedAuthority("ROLE_USER"));
    }
}
