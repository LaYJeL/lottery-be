package com.game.lottery.service.ledger;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Nightly ledger integrity check (spec 6.2, 4.5 job pattern); tests call {@link LedgerIntegrityChecker} directly. */
@Slf4j
@Component
@RequiredArgsConstructor
public class LedgerIntegrityJob {

    private final LedgerIntegrityChecker checker;

    @Scheduled(cron = "${app.ledger.integrity-check-cron}")
    @SchedulerLock(name = "ledgerIntegrityCheck", lockAtMostFor = "PT30M", lockAtLeastFor = "PT1M")
    public void run() {
        try {
            checker.run();
        } catch (RuntimeException ex) {
            // Never break the scheduler (AGENTS 3.14); the failure itself must page like a violation
            log.error("Ledger integrity check failed to run", ex);
        }
    }
}
