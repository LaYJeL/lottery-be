package com.game.lottery.service.phone;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;

/** Thin daily job wrapper (spec 4.5 job pattern); tests call {@link VerificationCodeCleanupService} directly. */
@Slf4j
@Component
@RequiredArgsConstructor
public class VerificationCodeCleanupJob {

    private final VerificationCodeCleanupService cleanupService;
    private final Clock clock;

    @Scheduled(cron = "${app.phone-verification.cleanup-cron}")
    @SchedulerLock(name = "verificationCodeCleanup", lockAtMostFor = "PT10M", lockAtLeastFor = "PT30S")
    public void run() {
        try {
            cleanupService.purge(Instant.now(clock));
        } catch (RuntimeException ex) {
            // Never break the scheduler (AGENTS 3.14)
            log.error("Verification code cleanup failed", ex);
        }
    }
}
