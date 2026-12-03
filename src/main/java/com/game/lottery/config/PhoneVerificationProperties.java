package com.game.lottery.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

import java.time.Duration;

/**
 * Phone verification hardening ({@code app.phone-verification}, spec 4.8).
 */
@Getter
@Setter
@Configuration
@ConfigurationProperties(prefix = "app.phone-verification")
public class PhoneVerificationProperties {

    /** Per user AND per phone number; durable (counted in {@code verification_codes}). */
    private int maxSendsPerHour = 3;
    private int maxSendsPerDay = 10;
    /** {@code 0XXXXXXXXX -> +<code>XXXXXXXXX} during E.164 normalization. */
    private String localTrunkCountryCode = "380";
    /** Rows older than this are purged by the daily cleanup job. */
    private Duration codeRetention = Duration.ofDays(7);
    /** Cron of {@code VerificationCodeCleanupJob}; {@code -} disables it. */
    private String cleanupCron = "0 10 4 * * *";
}
