package com.game.lottery.support;

import com.game.lottery.TestcontainersConfiguration;
import com.game.lottery.service.ledger.LedgerIntegrityChecker;
import org.junit.jupiter.api.AfterEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.JwtRequestPostProcessor;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;

/**
 * Base class for Testcontainers integration tests (spec 12.3): full context, MockMvc with the real security filter
 * chain, rate limiting and all scheduled jobs disabled, and a {@link MutableClock} replacing the {@code Clock} bean.
 * <p>
 * Do not annotate subclasses that exercise money flows with {@code @Transactional}; use fresh random users instead.
 * After each test the ledger integrity checks (spec 6.2) must pass, so every test must leave a consistent ledger.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import({ TestcontainersConfiguration.class, IntegrationTestBase.MutableClockConfiguration.class })
@TestPropertySource(properties = {
        "app.rate-limit.enabled=false",
        "app.networks.secrets.bitlabs=test-secret",
        "app.networks.secrets.cpxresearch=test-cpx-secret",
        "app.networks.public-base-url=http://localhost",
        "app.clicks.ip-hash-pepper=pepper",
        "app.conversions.release-cron=-",
        "app.conversions.rematch-cron=-",
        "app.idempotency.cleanup-cron=-",
        "app.ledger.integrity-check-cron=-",
        "app.phone-verification.cleanup-cron=-",
        "spring.jpa.hibernate.ddl-auto=validate"
})
public abstract class IntegrationTestBase {

    @Autowired
    protected MockMvc mockMvc;

    @Autowired
    protected MutableClock clock;

    @Autowired
    protected LedgerIntegrityChecker ledgerIntegrityChecker;

    @AfterEach
    void verifyLedgerAndResetClock() {
        try {
            assertThat(ledgerIntegrityChecker.run()).as("ledger integrity violations").isEmpty();
        } finally {
            clock.reset();
        }
    }

    /** JWT for a user; the subject must be a UUID because it becomes the user id on first request. */
    protected JwtRequestPostProcessor userJwt(UUID userId) {
        return jwt().jwt(j -> j.subject(userId.toString()).claim("auth_time", clock.instant().getEpochSecond()))
                .authorities(new SimpleGrantedAuthority("ROLE_USER"));
    }

    /** JWT for an admin; use a different subject than the user whose resources are being decided. */
    protected JwtRequestPostProcessor adminJwt(UUID adminId) {
        return jwt().jwt(j -> j.subject(adminId.toString()).claim("auth_time", clock.instant().getEpochSecond()))
                .authorities(new SimpleGrantedAuthority("ROLE_USER"), new SimpleGrantedAuthority("ROLE_ADMIN"));
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class MutableClockConfiguration {

        @Bean
        @Primary
        MutableClock mutableClock() {
            return new MutableClock();
        }
    }
}
