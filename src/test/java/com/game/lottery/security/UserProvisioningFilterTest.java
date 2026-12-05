package com.game.lottery.security;

import com.game.lottery.exception.InternalInvariantException;
import com.game.lottery.service.UserProvisioningService;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.web.servlet.HandlerExceptionResolver;
import org.springframework.web.servlet.ModelAndView;

import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Provisioning failures are rendered by GlobalExceptionHandler as ErrorResponse (spec 9.3), not by the container. */
class UserProvisioningFilterTest {

    private final UserProvisioningService provisioningService = mock(UserProvisioningService.class);
    private final HandlerExceptionResolver resolver = mock(HandlerExceptionResolver.class);
    private final FilterChain chain = mock(FilterChain.class);
    private final UserProvisioningFilter filter = new UserProvisioningFilter(provisioningService, resolver);
    private final MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/users/me");
    private final MockHttpServletResponse response = new MockHttpServletResponse();
    private Jwt jwt;

    @BeforeEach
    void authenticate() {
        jwt = Jwt.withTokenValue("token").header("alg", "none").subject(UUID.randomUUID().toString()).build();
        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt));
        when(resolver.resolveException(any(), any(), isNull(), any())).thenReturn(new ModelAndView());
    }

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void doFilter_shouldHandOverToExceptionResolver_whenProvisioningThrowsDomainException() throws Exception {
        InternalInvariantException failure = new InternalInvariantException("User provisioning conflict");
        when(provisioningService.ensureUserExists(jwt)).thenThrow(failure);

        filter.doFilter(request, response, chain);

        verify(resolver).resolveException(eq(request), eq(response), isNull(), eq(failure));
        verify(chain, never()).doFilter(any(), any());
    }

    @Test
    void doFilter_shouldHandOverToExceptionResolver_whenProvisioningThrowsInfrastructureException() throws Exception {
        CannotCreateTransactionException failure = new CannotCreateTransactionException("database down");
        when(provisioningService.ensureUserExists(jwt)).thenThrow(failure);

        filter.doFilter(request, response, chain);

        verify(resolver).resolveException(eq(request), eq(response), isNull(), eq(failure));
        verify(chain, never()).doFilter(any(), any());
    }
}
