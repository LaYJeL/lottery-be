package com.game.lottery.integration;

import com.game.lottery.enums.TaskActionType;
import com.game.lottery.enums.TaskCategory;
import com.game.lottery.enums.TaskStatus;
import com.game.lottery.exception.TaskNotClaimableException;
import com.game.lottery.model.Task;
import com.game.lottery.model.UserTaskProgress;
import com.game.lottery.persistence.LockTimeouts;
import com.game.lottery.repository.TaskRepository;
import com.game.lottery.repository.UserProfileRepository;
import com.game.lottery.repository.UserRepository;
import com.game.lottery.repository.UserTaskProgressRepository;
import com.game.lottery.service.GamificationService;
import com.game.lottery.service.UserProvisioningService;
import com.game.lottery.support.IntegrationTestBase;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Spec 4.6: concurrent claims of the same completed task credit reputation exactly once, and claims of the same task
 * by different users do not wait on each other (the shared task row is not locked).
 */
class GamificationClaimConcurrencyIT extends IntegrationTestBase {

    private static final int REWARD_POINTS = 10;
    private static final long TIMEOUT_SECONDS = 15;
    /** Must stay well below app.db.lock-timeout (5 s) so a blocked claim would surface as a failure. */
    private static final Duration NON_BLOCKING_BUDGET = Duration.ofSeconds(3);

    @Autowired
    private GamificationService gamificationService;
    @Autowired
    private UserProvisioningService userProvisioningService;
    @Autowired
    private TaskRepository taskRepository;
    @Autowired
    private UserTaskProgressRepository progressRepository;
    @Autowired
    private UserProfileRepository userProfileRepository;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private LockTimeouts lockTimeouts;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private PlatformTransactionManager transactionManager;
    @PersistenceContext
    private EntityManager entityManager;

    private TransactionTemplate tx;
    private ExecutorService executor;

    @BeforeEach
    void setUp() {
        tx = new TransactionTemplate(transactionManager);
        executor = Executors.newFixedThreadPool(4);
    }

    @AfterEach
    void tearDown() {
        executor.shutdownNow();
    }

    @Test
    void claimReward_shouldCreditOnce_whenSameTaskClaimedWhileFirstClaimHoldsLock() throws Exception {
        UUID userId = newUser();
        Task task = newTask();
        completedProgress(userId, task);
        int reputationBefore = reputation(userId);

        CountDownLatch firstClaimed = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        Future<Throwable> first = executor.submit(() -> attempt(() -> tx.executeWithoutResult(status -> {
            gamificationService.claimReward(userId, task.getId());
            firstClaimed.countDown();
            await(releaseFirst); // keep the row locks until the second claim is waiting
        })));
        assertThat(firstClaimed.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)).isTrue();

        Future<Throwable> second = executor.submit(() -> attempt(
                () -> gamificationService.claimReward(userId, task.getId())));
        awaitBackendWaitingOnLock();
        releaseFirst.countDown();

        assertThat(first.get(TIMEOUT_SECONDS, TimeUnit.SECONDS)).isNull();
        assertThat(second.get(TIMEOUT_SECONDS, TimeUnit.SECONDS)).isInstanceOf(TaskNotClaimableException.class);
        assertThat(reputation(userId)).isEqualTo(reputationBefore + REWARD_POINTS);
        assertThat(progressStatus(userId, task)).isEqualTo(TaskStatus.CLAIMED);
    }

    @Test
    void claimReward_shouldCreditOnce_whenTwoClaimsRace() throws Exception {
        for (int round = 0; round < 5; round++) {
            UUID userId = newUser();
            Task task = newTask();
            completedProgress(userId, task);
            int reputationBefore = reputation(userId);

            CountDownLatch start = new CountDownLatch(1);
            List<Future<Throwable>> results = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                results.add(executor.submit(() -> {
                    await(start);
                    return attempt(() -> gamificationService.claimReward(userId, task.getId()));
                }));
            }
            start.countDown();

            List<Throwable> outcomes = new ArrayList<>();
            for (Future<Throwable> result : results) {
                outcomes.add(result.get(TIMEOUT_SECONDS, TimeUnit.SECONDS));
            }
            assertThat(outcomes.stream().filter(Objects::isNull).count()).as("successful claims").isEqualTo(1);
            assertThat(outcomes.stream().filter(Objects::nonNull))
                    .allMatch(TaskNotClaimableException.class::isInstance);
            assertThat(reputation(userId)).isEqualTo(reputationBefore + REWARD_POINTS);
        }
    }

    @Test
    void claimReward_shouldNotBlock_whenOtherUserClaimsSameTaskConcurrently() throws Exception {
        Task task = newTask();
        UUID userA = newUser();
        UUID userB = newUser();
        completedProgress(userA, task);
        completedProgress(userB, task);
        int reputationA = reputation(userA);
        int reputationB = reputation(userB);

        CountDownLatch aClaimed = new CountDownLatch(1);
        CountDownLatch releaseA = new CountDownLatch(1);
        Future<Throwable> claimA = executor.submit(() -> attempt(() -> tx.executeWithoutResult(status -> {
            gamificationService.claimReward(userA, task.getId());
            aClaimed.countDown();
            await(releaseA); // user A's transaction keeps its locks open
        })));
        assertThat(aClaimed.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)).isTrue();

        long startNanos = System.nanoTime();
        Throwable claimB = executor.submit(() -> attempt(() -> gamificationService.claimReward(userB, task.getId())))
                .get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        Duration elapsed = Duration.ofNanos(System.nanoTime() - startNanos);
        releaseA.countDown();

        assertThat(claimB).as("user B's claim while user A holds its locks").isNull();
        assertThat(elapsed).isLessThan(NON_BLOCKING_BUDGET);
        assertThat(claimA.get(TIMEOUT_SECONDS, TimeUnit.SECONDS)).isNull();
        assertThat(reputation(userA)).isEqualTo(reputationA + REWARD_POINTS);
        assertThat(reputation(userB)).isEqualTo(reputationB + REWARD_POINTS);
    }

    @Test
    void lockTimeouts_shouldApplyToTransactionConnection_andRequireTransaction() {
        String lockTimeout = tx.execute(status -> {
            lockTimeouts.apply();
            // Same connection as JPA: the setting is visible to the EntityManager
            return (String) entityManager.createNativeQuery("SHOW lock_timeout").getSingleResult();
        });

        assertThat(lockTimeout).isEqualTo("5s");
        assertThrows(IllegalTransactionStateException.class, () -> lockTimeouts.apply());
    }

    private UUID newUser() {
        UUID id = UUID.randomUUID();
        Jwt jwt = Jwt.withTokenValue("token")
                .header("alg", "none")
                .subject(id.toString())
                .claim("email", id + "@claim-it.test")
                .build();
        return userProvisioningService.ensureUserExists(jwt);
    }

    private Task newTask() {
        // Inactive so login/action events never touch it; claimReward does not require an active task
        return taskRepository.save(Task.builder()
                .title("Claim concurrency IT " + UUID.randomUUID())
                .category(TaskCategory.ONETIME)
                .actionType(TaskActionType.VOTE)
                .targetCount(1)
                .rewardPoints(REWARD_POINTS)
                .rewardCurrency(BigDecimal.ZERO)
                .isActive(false)
                .build());
    }

    private void completedProgress(UUID userId, Task task) {
        tx.executeWithoutResult(status -> progressRepository.save(UserTaskProgress.builder()
                .user(userRepository.getReferenceById(userId))
                .task(taskRepository.getReferenceById(task.getId()))
                .currentCount(1)
                .status(TaskStatus.COMPLETED)
                .build()));
    }

    private int reputation(UUID userId) {
        return userProfileRepository.findById(userId).orElseThrow().getReputation();
    }

    private TaskStatus progressStatus(UUID userId, Task task) {
        return progressRepository.findByUserIdAndTaskId(userId, task.getId()).orElseThrow().getStatus();
    }

    /** Polls pg_stat_activity until another backend waits on a lock (the second claim), max 4 s. */
    private void awaitBackendWaitingOnLock() throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(4).toNanos();
        while (System.nanoTime() < deadline) {
            Integer waiting = jdbcTemplate.queryForObject(
                    "select count(*) from pg_stat_activity where wait_event_type = 'Lock' "
                            + "and datname = current_database()",
                    Integer.class);
            if (waiting != null && waiting > 0) {
                return;
            }
            TimeUnit.MILLISECONDS.sleep(20);
        }
        throw new AssertionError("second claim never waited on the progress row lock");
    }

    private static Throwable attempt(Runnable action) {
        try {
            action.run();
            return null;
        } catch (Throwable ex) {
            return ex;
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                throw new IllegalStateException("latch timed out");
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(ex);
        }
    }
}
