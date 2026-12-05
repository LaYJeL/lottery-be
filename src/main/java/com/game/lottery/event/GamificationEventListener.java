package com.game.lottery.event;

import com.game.lottery.enums.TaskActionType;
import com.game.lottery.persistence.PgErrors;
import com.game.lottery.service.GamificationService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Component
@RequiredArgsConstructor
@Slf4j
public class GamificationEventListener {

    /** One progress row per user and task. */
    static final String UK_USER_TASK_PROGRESS = "uk_user_task_progress";

    private final GamificationService gamificationService;

    // Note: there is no @EnableAsync, so this runs synchronously in the publisher's thread (and transaction, if any).
    // See IMPLEMENTATION_NOTES "Review fixes for the smoke-test branch" before enabling async processing.
    @Async
    @EventListener
    public void handleTaskAction(TaskActionEvent event) {
        log.debug("Received gamification event for user {}: {} x{}",
                event.getUserId(), event.getActionType(), event.getQuantity());

        try {
            gamificationService.processAction(event.getUserId(), event.getActionType(), event.getQuantity());
        } catch (DataIntegrityViolationException e) {
            if (!PgErrors.isUniqueViolation(e, UK_USER_TASK_PROGRESS)) {
                log.error("Error processing gamification event", e);
            } else if (TransactionSynchronizationManager.isActualTransactionActive()) {
                // processAction joined the publisher's transaction, which PostgreSQL has now aborted: the publisher's
                // whole operation rolls back at commit, so this is not a benign lost race
                log.error("Concurrent {} event of user {} created the task progress row first inside the publisher's "
                        + "transaction; that transaction will roll back", event.getActionType(), event.getUserId(), e);
            } else if (event.getActionType() == TaskActionType.LOGIN) {
                // The parallel first requests after a login each publish LOGIN; one of them created the progress row
                // and counted the login (LOGIN counts at most once per day anyway)
                log.debug("Concurrent LOGIN event of user {} created the task progress row first; nothing to count",
                        event.getUserId());
            } else {
                log.warn("Concurrent {} event of user {} created the task progress row first; this event was not "
                        + "counted", event.getActionType(), event.getUserId());
            }
        } catch (Exception e) {
            log.error("Error processing gamification event", e);
        }
    }
}
