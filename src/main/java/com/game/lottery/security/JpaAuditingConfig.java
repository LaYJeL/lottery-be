package com.game.lottery.security;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.auditing.DateTimeProvider;
import org.springframework.data.domain.AuditorAware;
import org.springframework.data.jpa.repository.config.EnableJpaAuditing;

import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

@Configuration
@EnableJpaAuditing(auditorAwareRef = "auditorAware", dateTimeProviderRef = "auditingDateTimeProvider")
public class JpaAuditingConfig {

    @Bean
    public AuditorAware<UUID> auditorAware() {
        return new UuidAuditorAware();
    }

    /**
     * {@code created_at} / {@code modified_at} come from the application {@link Clock} (spec 4.5), so time windows
     * that compare them with {@code Instant.now(clock)} (redemption caps, matured credits, stats) use one time source.
     * Falls back to the system UTC clock in slices that import this configuration without {@code ClockConfig}
     * (e.g. {@code @DataJpaTest}).
     */
    @Bean
    public DateTimeProvider auditingDateTimeProvider(ObjectProvider<Clock> clockProvider) {
        Clock clock = clockProvider.getIfAvailable(Clock::systemUTC);
        return () -> Optional.of(Instant.now(clock));
    }
}
