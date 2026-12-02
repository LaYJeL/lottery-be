package com.game.lottery.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/**
 * Postback raw-log settings ({@code app.postback}, spec 7.6 step 7).
 */
@Getter
@Setter
@Configuration
@ConfigurationProperties(prefix = "app.postback")
public class PostbackProperties {

    private RawLog rawLog = new RawLog();

    @Getter
    @Setter
    public static class RawLog {
        /** {@code raw_query} cap for fully logged requests. */
        private int fullMaxChars = 2048;
        /** {@code raw_query} cap for sampled rows (rejected / unauthenticated traffic). */
        private int sampledMaxChars = 1024;
        /** Sampled rows per network and minute. */
        private int sampledPerMinute = 10;
    }
}
