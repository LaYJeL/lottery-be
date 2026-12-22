package com.game.lottery.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

import java.time.Duration;

/**
 * SMS sending ({@code app.sms}). An unknown provider name fails at startup.
 */
@Getter
@Setter
@Configuration
@ConfigurationProperties(prefix = "app.sms")
public class SmsProperties {

    public static final String PROVIDER = "app.sms.provider";
    public static final String NONE = "none";
    public static final String TURBOSMS = "turbosms";

    public enum Provider {
        /** The mock in the {@code local} profile, otherwise phone codes are switched off. */
        NONE,
        TURBOSMS
    }

    private Provider provider = Provider.NONE;
    private Turbosms turbosms = new Turbosms();

    @Getter
    @Setter
    public static class Turbosms {
        private String baseUrl = "https://api.turbosms.ua";
        private String token = "";
        /** Sender name registered at TurboSMS. */
        private String sender = "";
        private Duration connectTimeout = Duration.ofSeconds(5);
        private Duration readTimeout = Duration.ofSeconds(10);
    }
}
