package com.game.lottery.security;

import com.game.lottery.service.UserProvisioningService;
import com.game.lottery.support.ControllerSliceTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.startsWith;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Filter-level security failures (no token, invalid token, admin URL rule) return the {@code ErrorResponse} JSON of
 * spec 9.3 instead of Spring's empty 401/403 bodies.
 */
@ControllerSliceTest(controllers = SecurityErrorResponseTest.ProbeController.class)
// Nested classes of test classes are skipped by component scanning (TestTypeExcludeFilter): register explicitly
@Import(SecurityErrorResponseTest.ProbeController.class)
class SecurityErrorResponseTest {

    private static final String USER_PATH = "/api/v1/security-probe";
    private static final String ADMIN_PATH = "/api/v1/admin/security-probe";

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private UserProvisioningService userProvisioningService;

    @MockBean
    private JwtDecoder jwtDecoder;

    @BeforeEach
    void setUp() {
        when(jwtDecoder.decode(anyString())).thenThrow(new BadJwtException("signature invalid"));
    }

    @Test
    void request_shouldReturn401Json_whenNoToken() throws Exception {
        mockMvc.perform(get(USER_PATH))
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(header().string(HttpHeaders.WWW_AUTHENTICATE, startsWith("Bearer")))
                .andExpect(jsonPath("$.status").value(401))
                .andExpect(jsonPath("$.error").value("UNAUTHORIZED"))
                .andExpect(jsonPath("$.message").value("Authentication required"))
                .andExpect(jsonPath("$.path").value(USER_PATH))
                .andExpect(jsonPath("$.timestamp").value(notNullValue()));
    }

    @Test
    void request_shouldReturn401Json_whenTokenInvalid() throws Exception {
        mockMvc.perform(get(USER_PATH).header(HttpHeaders.AUTHORIZATION, "Bearer not-a-valid-jwt"))
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(header().string(HttpHeaders.WWW_AUTHENTICATE, containsString("invalid_token")))
                .andExpect(jsonPath("$.status").value(401))
                .andExpect(jsonPath("$.error").value("UNAUTHORIZED"))
                .andExpect(jsonPath("$.path").value(USER_PATH));
    }

    @Test
    void adminUrlRule_shouldReturn401Json_whenNoToken() throws Exception {
        mockMvc.perform(get(ADMIN_PATH))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("UNAUTHORIZED"))
                .andExpect(jsonPath("$.path").value(ADMIN_PATH));
    }

    @Test
    void adminUrlRule_shouldReturn403Json_whenTokenHasNoAdminRole() throws Exception {
        mockMvc.perform(get(ADMIN_PATH).with(jwt().jwt(j -> j.subject(UUID.randomUUID().toString()))
                        .authorities(new SimpleGrantedAuthority("ROLE_USER"))))
                .andExpect(status().isForbidden())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.status").value(403))
                .andExpect(jsonPath("$.error").value("FORBIDDEN"))
                .andExpect(jsonPath("$.message").value("Access denied"))
                .andExpect(jsonPath("$.path").value(ADMIN_PATH));
    }

    @Test
    void adminUrlRule_shouldAllow_whenTokenHasAdminRole() throws Exception {
        mockMvc.perform(get(ADMIN_PATH).with(jwt().jwt(j -> j.subject(UUID.randomUUID().toString()))
                        .authorities(new SimpleGrantedAuthority("ROLE_ADMIN"))))
                .andExpect(status().isOk());
    }

    @RestController
    static class ProbeController {

        @GetMapping(USER_PATH)
        String user() {
            return "user";
        }

        @GetMapping(ADMIN_PATH)
        String admin() {
            return "admin";
        }
    }
}
