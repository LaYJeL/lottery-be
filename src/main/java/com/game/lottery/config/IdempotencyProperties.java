package com.game.lottery.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

import java.time.Duration;

/**
 * {@code X-Idempotency-Key} handling ({@code app.idempotency}, spec 8.1).
 */
@Getter
@Setter
@Configuration
@ConfigurationProperties(prefix = "app.idempotency")
public class IdempotencyProperties {

    private Duration ttl = Duration.ofHours(24);
    private Duration inProgressTimeout = Duration.ofMinutes(2);
    private String cleanupCron = "0 17 * * * *";
}
