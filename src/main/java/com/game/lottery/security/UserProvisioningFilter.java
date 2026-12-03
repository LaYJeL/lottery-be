package com.game.lottery.security;

import com.game.lottery.service.UserProvisioningService;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.UUID;

@lombok.extern.slf4j.Slf4j
@RequiredArgsConstructor
public class UserProvisioningFilter extends OncePerRequestFilter {

    private final UserProvisioningService userProvisioningService;

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        try {
            Authentication auth = SecurityContextHolder.getContext().getAuthentication();

            if (auth instanceof JwtAuthenticationToken jwtAuth) {
                UUID userId = userProvisioningService.ensureUserExists(jwtAuth.getToken());
                // Never log the Authentication / token / claims (PII); userId and URI only.
                log.debug("Provisioned userId={} uri={}", userId, request.getRequestURI());
                CurrentUser.set(userId);
            }

            filterChain.doFilter(request, response);
        } catch (Exception e) {
            log.error("Error in UserProvisioningFilter for uri={}", request.getRequestURI(), e);
            throw e;
        } finally {
            CurrentUser.clear();
        }
    }
}
