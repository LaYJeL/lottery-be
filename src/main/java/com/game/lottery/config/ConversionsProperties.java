package com.game.lottery.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/**
 * Conversion hold release and re-match jobs ({@code app.conversions}, spec 7.6.3, 7.8). The cron expressions are
 * read by the job annotations through placeholders; {@code -} disables a job.
 */
@Getter
@Setter
@Configuration
@ConfigurationProperties(prefix = "app.conversions")
public class ConversionsProperties {

    private String releaseCron = "0 */5 * * * *";
    private int releaseBatchSize = 200;
    private int releaseMaxBatchesPerRun = 10;
    private int maxReleaseAttempts = 5;
    private int maxHoldDays = 180;
    private String rematchCron = "0 45 3 * * *";
}
