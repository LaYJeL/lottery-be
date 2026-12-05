package com.game.lottery.integration;

import com.game.lottery.support.IntegrationTestBase;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.security.oauth2.resource.OAuth2ResourceServerProperties;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Default configuration hardening (spec 4.3/4.4): Swagger off, public health only, CORS headers for idempotency and
 * rate limiting, JWT audience, no secret defaults.
 */
class SecurityHardeningIT extends IntegrationTestBase {

    private static final String FRONTEND_ORIGIN = "http://localhost:5173";

    @Autowired
    private OAuth2ResourceServerProperties resourceServerProperties;

    @Autowired
    private Environment environment;

    @Test
    void openApiDocs_shouldBeDisabled_byDefault() throws Exception {
        mockMvc.perform(get("/v3/api-docs")).andExpect(status().isNotFound());
        mockMvc.perform(get("/swagger-ui/index.html")).andExpect(status().isNotFound());
    }

    @Test
    void actuatorHealth_shouldBePublic_withoutDetails() throws Exception {
        mockMvc.perform(get("/actuator/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"))
                .andExpect(jsonPath("$.components").doesNotExist());
    }

    @Test
    void actuatorInfo_shouldRequireAuthentication() throws Exception {
        mockMvc.perform(get("/actuator/info"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("UNAUTHORIZED"))
                .andExpect(jsonPath("$.path").value("/actuator/info"));
    }

    @Test
    void protectedEndpoint_shouldReturn401Json_whenNoToken() throws Exception {
        mockMvc.perform(get("/api/v1/points/balance"))
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.status").value(401))
                .andExpect(jsonPath("$.error").value("UNAUTHORIZED"));
    }

    @Test
    void protectedEndpoint_shouldNotCreateHttpSession_whenNoToken() throws Exception {
        // Stateless JWT API: an anonymous 401 must not store the request in a new server session (JSESSIONID)
        MvcResult result = mockMvc.perform(get("/api/v1/points/balance"))
                .andExpect(status().isUnauthorized())
                .andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE))
                .andReturn();
        assertThat(result.getRequest().getSession(false)).isNull();
    }

    @Test
    void adminEndpoint_shouldReturn403Json_whenUserIsNotAdmin() throws Exception {
        mockMvc.perform(get("/api/v1/admin/networks").with(userJwt(UUID.randomUUID())))
                .andExpect(status().isForbidden())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.status").value(403))
                .andExpect(jsonPath("$.error").value("FORBIDDEN"))
                .andExpect(jsonPath("$.path").value("/api/v1/admin/networks"));
    }

    @Test
    void corsPreflight_shouldAllowIdempotencyKeyHeader() throws Exception {
        mockMvc.perform(options("/api/v1/wallet/deposit")
                        .header(HttpHeaders.ORIGIN, FRONTEND_ORIGIN)
                        .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "POST")
                        .header(HttpHeaders.ACCESS_CONTROL_REQUEST_HEADERS, "authorization,x-idempotency-key"))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_HEADERS,
                        containsString("x-idempotency-key")));
    }

    @Test
    void corsResponse_shouldExposeRetryAfterReplayAndLocationHeaders() throws Exception {
        mockMvc.perform(get("/actuator/health").header(HttpHeaders.ORIGIN, FRONTEND_ORIGIN))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_EXPOSE_HEADERS, containsString("Retry-After")))
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_EXPOSE_HEADERS,
                        containsString("X-Idempotent-Replayed")))
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_EXPOSE_HEADERS, containsString("Location")));
    }

    @Test
    void jwtAudience_shouldDefaultToLotteryBackend() {
        assertThat(resourceServerProperties.getJwt().getAudiences()).containsExactly("lottery-backend");
    }

    @Test
    void secrets_shouldHaveNoCommittedDefaults() {
        assertThat(environment.getProperty("keycloak.credentials.secret")).isEmpty();
        assertThat(environment.getProperty("app.networks.secrets.bitlabs")).isEqualTo("test-secret"); // IT override
        assertThat(environment.getProperty("app.offerwall.bitlabs.app-token")).isEmpty();
        assertThat(environment.getProperty("server.forward-headers-strategy")).isEqualTo("none");
    }
}
