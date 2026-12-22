package com.game.lottery.config;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Pattern;
import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.validation.annotation.Validated;

import java.time.Duration;
import java.util.List;

/**
 * Phone verification hardening ({@code app.phone-verification}, spec 4.8).
 */
@Getter
@Setter
@Validated
@Configuration
@ConfigurationProperties(prefix = "app.phone-verification")
public class PhoneVerificationProperties {

    /** Per user AND per phone number; durable (counted in {@code verification_codes}). */
    private int maxSendsPerHour = 3;
    private int maxSendsPerDay = 10;
    /** {@code 0XXXXXXXXX -> +<code>XXXXXXXXX} during E.164 normalization. */
    private String localTrunkCountryCode = "380";
    /** Country calling codes that codes are sent to. Keeps bots from running up a bill for expensive foreign SMS. */
    @NotEmpty
    private List<String> allowedCallingCodes = List.of("380");
    /** Text of the SMS. One segment holds 70 characters when the text has Cyrillic letters, 160 otherwise. */
    @NotBlank
    @Pattern(regexp = ".*\\{code}.*", message = "must contain {code}")
    private String messageTemplate = "LuckyPlay: ваш код {code}. Нікому його не повідомляйте.";
    /** Rows older than this are purged by the daily cleanup job. */
    private Duration codeRetention = Duration.ofDays(7);
    /** Cron of {@code VerificationCodeCleanupJob}; {@code -} disables it. */
    private String cleanupCron = "0 10 4 * * *";
}
