package com.game.lottery.security;

import com.game.lottery.config.SecurityProperties;
import com.game.lottery.exception.ReauthRequiredException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;

/**
 * Requires a recent interactive login for sensitive operations, based on the token's {@code auth_time} claim.
 * Fails closed: a token without {@code auth_time} is rejected.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ReauthGuard {

    static final String AUTH_TIME_CLAIM = "auth_time";

    private final SecurityProperties securityProperties;
    private final Clock clock;

    public void requireRecentAuth(Jwt jwt) {
        Instant authTime = readAuthTime(jwt);
        if (authTime == null) {
            log.warn("Re-authentication required: token has no auth_time, userId={}", CurrentUser.get());
            throw new ReauthRequiredException();
        }
        Instant oldestAccepted = Instant.now(clock).minus(securityProperties.getReauthMaxAge());
        if (authTime.isBefore(oldestAccepted)) {
            log.debug("Re-authentication required: auth_time too old, userId={}", CurrentUser.get());
            throw new ReauthRequiredException();
        }
    }

    private static Instant readAuthTime(Jwt jwt) {
        if (jwt == null) {
            return null;
        }
        try {
            return jwt.getClaimAsInstant(AUTH_TIME_CLAIM);
        } catch (IllegalArgumentException ex) {
            // Unparseable claim value: treat as missing (fail closed)
            return null;
        }
    }
}
