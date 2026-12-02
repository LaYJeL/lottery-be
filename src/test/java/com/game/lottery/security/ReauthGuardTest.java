package com.game.lottery.security;

import com.game.lottery.config.SecurityProperties;
import com.game.lottery.exception.ReauthRequiredException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.Jwt;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ReauthGuardTest {

    private static final Instant NOW = Instant.parse("2026-12-02T20:00:00Z");

    private ReauthGuard guard;

    @BeforeEach
    void setUp() {
        SecurityProperties properties = new SecurityProperties();
        properties.setReauthMaxAge(Duration.ofMinutes(5));
        guard = new ReauthGuard(properties, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    void requireRecentAuth_shouldPass_whenAuthTimeIsRecent() {
        Jwt jwt = jwtWithAuthTime(NOW.minusSeconds(60).getEpochSecond());

        assertThatCode(() -> guard.requireRecentAuth(jwt)).doesNotThrowAnyException();
    }

    @Test
    void requireRecentAuth_shouldPass_whenAuthTimeIsExactlyMaxAge() {
        Jwt jwt = jwtWithAuthTime(NOW.minus(Duration.ofMinutes(5)).getEpochSecond());

        assertThatCode(() -> guard.requireRecentAuth(jwt)).doesNotThrowAnyException();
    }

    @Test
    void requireRecentAuth_shouldThrow_whenAuthTimeIsTooOld() {
        Jwt jwt = jwtWithAuthTime(NOW.minus(Duration.ofMinutes(5)).minusSeconds(1).getEpochSecond());

        assertThatThrownBy(() -> guard.requireRecentAuth(jwt))
                .isInstanceOf(ReauthRequiredException.class)
                .satisfies(ex -> assertThat(((ReauthRequiredException) ex).getErrorCode())
                        .isEqualTo("REAUTH_REQUIRED"));
    }

    @Test
    void requireRecentAuth_shouldThrow_whenAuthTimeMissing() {
        Jwt jwt = Jwt.withTokenValue("t").header("alg", "none").subject("user").build();

        assertThatThrownBy(() -> guard.requireRecentAuth(jwt)).isInstanceOf(ReauthRequiredException.class);
    }

    @Test
    void requireRecentAuth_shouldThrow_whenAuthTimeUnparseable() {
        Jwt jwt = Jwt.withTokenValue("t").header("alg", "none").subject("user").claim("auth_time", "yesterday")
                .build();

        assertThatThrownBy(() -> guard.requireRecentAuth(jwt)).isInstanceOf(ReauthRequiredException.class);
    }

    @Test
    void requireRecentAuth_shouldThrow_whenJwtIsNull() {
        assertThatThrownBy(() -> guard.requireRecentAuth(null)).isInstanceOf(ReauthRequiredException.class);
    }

    private static Jwt jwtWithAuthTime(long epochSeconds) {
        return Jwt.withTokenValue("t").header("alg", "none").subject("user").claim("auth_time", epochSeconds).build();
    }
}
