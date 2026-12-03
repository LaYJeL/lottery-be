package com.game.lottery.exception;

import com.game.lottery.service.UserProvisioningService;
import com.game.lottery.support.ControllerSliceTest;
import jakarta.validation.ConstraintViolationException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.data.mapping.PropertyReferenceException;
import org.springframework.data.util.TypeInformation;
import org.springframework.http.MediaType;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.JwtRequestPostProcessor;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Error mapping of {@link GlobalExceptionHandler} (spec 9.3) and the two admin security layers (spec 4.4), exercised
 * through a slice with the real security configuration.
 */
@ControllerSliceTest(controllers = GlobalExceptionHandlerTest.ProbeController.class)
// Nested classes of test classes are skipped by component scanning (TestTypeExcludeFilter): register explicitly
@Import({ GlobalExceptionHandlerTest.ProbeController.class, GlobalExceptionHandlerTest.AdminUrlRuleProbeController.class })
class GlobalExceptionHandlerTest {

    private static final String BASE = "/api/v1/test-probe";

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private UserProvisioningService userProvisioningService;

    // --- ApiException -----------------------------------------------------------------------------------------

    @Test
    void apiException_shouldRenderStatusAndErrorCode_whenClientError() throws Exception {
        mockMvc.perform(get(BASE + "/feature-disabled").with(user()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.status").value(403))
                .andExpect(jsonPath("$.error").value("FEATURE_DISABLED"))
                .andExpect(jsonPath("$.message").value("Feature disabled: deposits"))
                .andExpect(jsonPath("$.path").value(BASE + "/feature-disabled"));
    }

    @Test
    void apiException_shouldSetRetryAfter_whenRateLimited() throws Exception {
        mockMvc.perform(get(BASE + "/rate-limited").with(user()))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().string("Retry-After", "42"))
                .andExpect(jsonPath("$.error").value("RATE_LIMITED"));
    }

    @Test
    void apiException_shouldHideDetails_whenServerError() throws Exception {
        mockMvc.perform(get(BASE + "/ledger-invariant").with(user()))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.error").value("INTERNAL_ERROR"))
                .andExpect(jsonPath("$.message").value("An unexpected error occurred. Please contact support."));
    }

    @Test
    void apiException_shouldHideDetails_whenInternalInvariantBroken() throws Exception {
        mockMvc.perform(get(BASE + "/internal-invariant").with(user()))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.error").value("INTERNAL_ERROR"))
                .andExpect(jsonPath("$.message").value("An unexpected error occurred. Please contact support."));
    }

    @Test
    void apiException_shouldReturn409_whenOfferwallIdentityConflicts() throws Exception {
        mockMvc.perform(get(BASE + "/identity-conflict").with(user()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("CONCURRENT_UPDATE"));
    }

    @Test
    void apiException_shouldRenderNotEligible_whenEligibleFromPresent() throws Exception {
        mockMvc.perform(get(BASE + "/not-eligible").with(user()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("REDEMPTION_NOT_ELIGIBLE"));
    }

    // --- Security ---------------------------------------------------------------------------------------------

    @Test
    void request_shouldReturn401_whenNoToken() throws Exception {
        mockMvc.perform(get(BASE + "/ok")).andExpect(status().isUnauthorized());
    }

    @Test
    void preAuthorize_shouldReturn403Json_whenUserIsNotAdmin() throws Exception {
        mockMvc.perform(get(BASE + "/admin-only").with(user()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("FORBIDDEN"));
    }

    @Test
    void preAuthorize_shouldAllow_whenUserIsAdmin() throws Exception {
        mockMvc.perform(get(BASE + "/admin-only").with(admin())).andExpect(status().isOk());
    }

    @Test
    void adminUrlRule_shouldReturn403_whenUserIsNotAdminEvenWithoutPreAuthorize() throws Exception {
        mockMvc.perform(get("/api/v1/admin/url-rule-probe").with(user())).andExpect(status().isForbidden());
    }

    @Test
    void adminUrlRule_shouldReturn401_whenNoToken() throws Exception {
        mockMvc.perform(get("/api/v1/admin/url-rule-probe")).andExpect(status().isUnauthorized());
    }

    @Test
    void adminUrlRule_shouldAllow_whenUserIsAdmin() throws Exception {
        mockMvc.perform(get("/api/v1/admin/url-rule-probe").with(admin())).andExpect(status().isOk());
    }

    @Test
    void authenticationException_shouldReturn401_whenThrownByHandler() throws Exception {
        mockMvc.perform(get(BASE + "/authentication").with(user()))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("UNAUTHORIZED"));
    }

    // --- Binding / validation ---------------------------------------------------------------------------------

    @Test
    void typeMismatch_shouldReturnInvalidParameter_whenUuidPathIsMalformed() throws Exception {
        mockMvc.perform(get(BASE + "/uuid/not-a-uuid").with(user()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("INVALID_PARAMETER"));
    }

    @Test
    void missingParameter_shouldReturnInvalidParameter() throws Exception {
        mockMvc.perform(get(BASE + "/param").with(user()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("INVALID_PARAMETER"));
    }

    @Test
    void methodValidation_shouldReturnValidationFailed_whenParameterConstraintViolated() throws Exception {
        mockMvc.perform(get(BASE + "/param").param("count", "0").with(user()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("VALIDATION_FAILED"));
    }

    @Test
    void bodyValidation_shouldReturnValidationFailed_whenBodyInvalid() throws Exception {
        mockMvc.perform(post(BASE + "/body").with(user())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("VALIDATION_FAILED"));
    }

    @Test
    void notReadable_shouldReturnInvalidParameter_whenJsonMalformed() throws Exception {
        mockMvc.perform(post(BASE + "/body").with(user())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{not json"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("INVALID_PARAMETER"));
    }

    @Test
    void missingHeader_shouldReturnIdempotencyKeyRequired_whenIdempotencyHeaderMissing() throws Exception {
        mockMvc.perform(post(BASE + "/idempotent").with(user()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("IDEMPOTENCY_KEY_REQUIRED"));
    }

    @Test
    void missingHeader_shouldReturnInvalidParameter_whenOtherHeaderMissing() throws Exception {
        mockMvc.perform(get(BASE + "/other-header").with(user()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("INVALID_PARAMETER"));
    }

    @Test
    void propertyReference_shouldReturnInvalidParameter() throws Exception {
        mockMvc.perform(get(BASE + "/property-reference").with(user()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("INVALID_PARAMETER"));
    }

    @Test
    void constraintViolation_shouldReturnValidationFailed() throws Exception {
        mockMvc.perform(get(BASE + "/constraint-violation").with(user()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("VALIDATION_FAILED"));
    }

    // --- Routing ----------------------------------------------------------------------------------------------

    @Test
    void unmappedPath_shouldReturnNotFound() throws Exception {
        mockMvc.perform(get("/api/v1/does-not-exist").with(user()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("NOT_FOUND"));
    }

    @Test
    void wrongMethod_shouldReturnMethodNotAllowed() throws Exception {
        mockMvc.perform(delete(BASE + "/ok").with(user()))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(jsonPath("$.error").value("METHOD_NOT_ALLOWED"));
    }

    @Test
    void wrongContentType_shouldReturnUnsupportedMediaType() throws Exception {
        mockMvc.perform(post(BASE + "/body").with(user())
                        .contentType(MediaType.TEXT_PLAIN)
                        .content("name=x"))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(jsonPath("$.error").value("UNSUPPORTED_MEDIA_TYPE"));
    }

    // --- Concurrency ------------------------------------------------------------------------------------------

    @Test
    void lockTimeout_shouldReturnConcurrentUpdate() throws Exception {
        mockMvc.perform(get(BASE + "/lock-timeout").with(user()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("CONCURRENT_UPDATE"));
    }

    @Test
    void optimisticLock_shouldReturnConcurrentUpdate() throws Exception {
        mockMvc.perform(get(BASE + "/optimistic-lock").with(user()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("CONCURRENT_UPDATE"));
    }

    private static JwtRequestPostProcessor user() {
        return jwt().jwt(j -> j.subject(UUID.randomUUID().toString()))
                .authorities(new SimpleGrantedAuthority("ROLE_USER"));
    }

    private static JwtRequestPostProcessor admin() {
        return jwt().jwt(j -> j.subject(UUID.randomUUID().toString()))
                .authorities(new SimpleGrantedAuthority("ROLE_ADMIN"));
    }

    record ProbeBody(@NotBlank String name) {
    }

    @RestController
    static class ProbeController {

        @GetMapping(BASE + "/ok")
        String ok() {
            return "ok";
        }

        @GetMapping(BASE + "/feature-disabled")
        String featureDisabled() {
            throw new FeatureDisabledException("deposits");
        }

        @GetMapping(BASE + "/rate-limited")
        String rateLimited() {
            throw new RateLimitExceededException(42);
        }

        @GetMapping(BASE + "/ledger-invariant")
        String ledgerInvariant() {
            throw new LedgerInvariantViolationException("legs do not sum to zero for account 123");
        }

        @GetMapping(BASE + "/internal-invariant")
        String internalInvariant() {
            throw new InternalInvariantException("Unknown rate-limit policy: typo");
        }

        @GetMapping(BASE + "/identity-conflict")
        String identityConflict() {
            throw new OfferwallIdentityConflictException("uid collisions");
        }

        @GetMapping(BASE + "/not-eligible")
        String notEligible() {
            throw new RedemptionNotEligibleException("Account too new", Instant.parse("2027-01-16T10:00:00Z"));
        }

        @GetMapping(BASE + "/admin-only")
        @PreAuthorize("hasRole('ADMIN')")
        String adminOnly() {
            return "admin";
        }

        @GetMapping(BASE + "/authentication")
        String authentication() {
            throw new BadCredentialsException("bad");
        }

        @GetMapping(BASE + "/uuid/{id}")
        String uuid(@PathVariable UUID id) {
            return id.toString();
        }

        @GetMapping(BASE + "/param")
        String param(@RequestParam @Min(1) int count) {
            return String.valueOf(count);
        }

        @PostMapping(BASE + "/body")
        String body(@Valid @RequestBody ProbeBody body) {
            return body.name();
        }

        @PostMapping(BASE + "/idempotent")
        String idempotent(@RequestHeader("X-Idempotency-Key") String key) {
            return key;
        }

        @GetMapping(BASE + "/other-header")
        String otherHeader(@RequestHeader("X-Other") String value) {
            return value;
        }

        @GetMapping(BASE + "/property-reference")
        String propertyReference() {
            throw new PropertyReferenceException("secretField", TypeInformation.of(ProbeBody.class), List.of());
        }

        @GetMapping(BASE + "/constraint-violation")
        String constraintViolation() {
            throw new ConstraintViolationException("invalid", Set.of());
        }

        @GetMapping(BASE + "/lock-timeout")
        String lockTimeout() {
            throw new CannotAcquireLockException("lock timeout");
        }

        @GetMapping(BASE + "/optimistic-lock")
        String optimisticLock() {
            throw new ObjectOptimisticLockingFailureException(ProbeBody.class, UUID.randomUUID());
        }
    }

    /** Admin path WITHOUT @PreAuthorize: only the URL rule in SecurityConfig protects it. */
    @RestController
    static class AdminUrlRuleProbeController {

        @GetMapping("/api/v1/admin/url-rule-probe")
        String probe() {
            return "admin";
        }
    }
}
