package com.game.lottery.service.conversion;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;

/** Thin job wrapper (spec 4.5 job pattern, 7.8); tests call {@link ConversionHoldReleaseService} directly. */
@Slf4j
@Component
@RequiredArgsConstructor
public class ConversionHoldReleaseJob {

    private final ConversionHoldReleaseService holdReleaseService;
    private final Clock clock;

    @Scheduled(cron = "${app.conversions.release-cron}")
    @SchedulerLock(name = "conversionHoldRelease", lockAtMostFor = "PT10M", lockAtLeastFor = "PT30S")
    public void run() {
        try {
            holdReleaseService.releaseDue(Instant.now(clock));
        } catch (RuntimeException ex) {
            // Never break the scheduler (AGENTS 3.14); per-item failures are handled inside the service
            log.error("Conversion hold release run failed", ex);
        }
    }
}
