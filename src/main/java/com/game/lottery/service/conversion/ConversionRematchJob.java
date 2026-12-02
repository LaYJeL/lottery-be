package com.game.lottery.service.conversion;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;

/** Nightly re-match sweep (spec 7.6.3, 4.5 job pattern); tests call {@link ConversionRematchService} directly. */
@Slf4j
@Component
@RequiredArgsConstructor
public class ConversionRematchJob {

    private final ConversionRematchService rematchService;
    private final Clock clock;

    @Scheduled(cron = "${app.conversions.rematch-cron}")
    @SchedulerLock(name = "conversionRematch", lockAtMostFor = "PT30M", lockAtLeastFor = "PT1M")
    public void run() {
        try {
            rematchService.run(Instant.now(clock));
        } catch (RuntimeException ex) {
            // Never break the scheduler (AGENTS 3.14)
            log.error("Conversion re-match run failed", ex);
        }
    }
}
