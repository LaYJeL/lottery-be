package com.game.lottery.service.idempotency;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;

/** Hourly purge of expired idempotency keys (spec 8.1 step 4, 4.5 job pattern); tests call the service directly. */
@Slf4j
@Component
@RequiredArgsConstructor
public class IdempotencyCleanupJob {

    private final IdempotencyService idempotencyService;
    private final Clock clock;

    @Scheduled(cron = "${app.idempotency.cleanup-cron}")
    @SchedulerLock(name = "idempotencyCleanup", lockAtMostFor = "PT10M", lockAtLeastFor = "PT30S")
    public void run() {
        try {
            idempotencyService.purgeExpired(Instant.now(clock));
        } catch (RuntimeException ex) {
            // Never break the scheduler (AGENTS 3.14)
            log.error("Idempotency key cleanup failed", ex);
        }
    }
}
