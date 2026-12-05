package com.game.lottery.event;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.game.lottery.enums.TaskActionType;
import com.game.lottery.service.GamificationService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.postgresql.util.PSQLException;
import org.postgresql.util.ServerErrorMessage;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doThrow;

/**
 * The parallel first requests after a login all publish a LOGIN event; for a user without a progress row only one of
 * them can insert it ({@code uk_user_task_progress}). That lost race is expected and must not be logged as an error.
 */
@ExtendWith(MockitoExtension.class)
class GamificationEventListenerTest {

    @Mock
    private GamificationService gamificationService;

    @InjectMocks
    private GamificationEventListener listener;

    private final Logger logger = (Logger) LoggerFactory.getLogger(GamificationEventListener.class);
    private ListAppender<ILoggingEvent> logs;
    private Level previousLevel;

    @BeforeEach
    void attachLogs() {
        logs = new ListAppender<>();
        logs.start();
        logger.addAppender(logs);
        previousLevel = logger.getLevel();
        logger.setLevel(Level.DEBUG);
    }

    @AfterEach
    void detachLogs() {
        logger.setLevel(previousLevel);
        logger.detachAppender(logs);
    }

    @Test
    void handleTaskAction_shouldNotLogError_whenConcurrentLoginEventCreatedTheProgressRowFirst() {
        UUID userId = UUID.randomUUID();
        doThrow(uniqueViolation("uk_user_task_progress"))
                .when(gamificationService).processAction(userId, TaskActionType.LOGIN, 1);

        listener.handleTaskAction(new TaskActionEvent(this, userId, TaskActionType.LOGIN, 1));

        assertThat(logs.list).noneMatch(e -> e.getLevel().isGreaterOrEqual(Level.WARN));
        assertThat(logs.list).anySatisfy(e -> {
            assertThat(e.getLevel()).isEqualTo(Level.DEBUG);
            assertThat(e.getFormattedMessage()).contains(userId.toString()).contains("LOGIN");
            assertThat(e.getThrowableProxy()).isNull();
        });
    }

    @Test
    void handleTaskAction_shouldWarnWithoutStackTrace_whenOtherActionLosesTheProgressRowRace() {
        UUID userId = UUID.randomUUID();
        doThrow(uniqueViolation("uk_user_task_progress"))
                .when(gamificationService).processAction(userId, TaskActionType.DEPOSIT, 1);

        listener.handleTaskAction(new TaskActionEvent(this, userId, TaskActionType.DEPOSIT, 1));

        assertThat(logs.list).noneMatch(e -> e.getLevel() == Level.ERROR);
        assertThat(logs.list).anySatisfy(e -> {
            assertThat(e.getLevel()).isEqualTo(Level.WARN);
            assertThat(e.getFormattedMessage()).contains(userId.toString()).contains("DEPOSIT");
            assertThat(e.getThrowableProxy()).isNull();
        });
    }

    @Test
    void handleTaskAction_shouldLogErrorWithStackTrace_whenProgressRowRaceHappensInsidePublisherTransaction() {
        UUID userId = UUID.randomUUID();
        doThrow(uniqueViolation("uk_user_task_progress"))
                .when(gamificationService).processAction(userId, TaskActionType.DEPOSIT, 1);

        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            listener.handleTaskAction(new TaskActionEvent(this, userId, TaskActionType.DEPOSIT, 1));
        } finally {
            TransactionSynchronizationManager.setActualTransactionActive(false);
        }

        assertThat(logs.list).anySatisfy(e -> {
            assertThat(e.getLevel()).isEqualTo(Level.ERROR);
            assertThat(e.getFormattedMessage()).contains(userId.toString()).contains("roll back");
            assertThat(e.getThrowableProxy()).isNotNull();
        });
    }

    @Test
    void handleTaskAction_shouldLogError_whenProcessingFailsOtherwise() {
        UUID userId = UUID.randomUUID();
        doThrow(uniqueViolation("some_other_constraint"))
                .when(gamificationService).processAction(userId, TaskActionType.LOGIN, 1);

        listener.handleTaskAction(new TaskActionEvent(this, userId, TaskActionType.LOGIN, 1));

        assertThat(logs.list).anySatisfy(e -> {
            assertThat(e.getLevel()).isEqualTo(Level.ERROR);
            assertThat(e.getThrowableProxy()).isNotNull();
        });
    }

    private static DataIntegrityViolationException uniqueViolation(String constraint) {
        return new DataIntegrityViolationException("duplicate key", new PSQLException(
                new ServerErrorMessage("SERROR\0C23505\0Mduplicate key value\0n" + constraint + "\0")));
    }
}
