package com.game.lottery.integration;

import com.game.lottery.service.UserProvisioningService;
import com.game.lottery.support.IntegrationTestBase;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.Jwt;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * First login of a new user (found by the joint smoke test): the SPA fires several API calls at once, and every one of
 * them provisions the user in {@code UserProvisioningFilter}. Only one insert can win; the others must use the winner's
 * row instead of failing with a duplicate key (which surfaced as HTTP 500 on the first dashboard load).
 */
class UserProvisioningRaceIT extends IntegrationTestBase {

    private static final int THREADS = 8;
    private static final long TIMEOUT_SECONDS = 20;

    @Autowired
    private UserProvisioningService userProvisioningService;
    @Autowired
    private DataSource dataSource;
    @Autowired
    private JdbcTemplate jdbcTemplate;

    private final ExecutorService executor = Executors.newFixedThreadPool(THREADS);

    @AfterEach
    void shutdownExecutor() {
        executor.shutdownNow();
    }

    @Test
    void ensureUserExists_shouldReturnExistingUser_whenConcurrentFirstRequestCommitsFirst() throws Exception {
        UUID userId = UUID.randomUUID();
        try (Connection other = dataSource.getConnection()) {
            // A concurrent first request: its insert is done but not committed yet
            other.setAutoCommit(false);
            insertUser(other, userId);

            Future<UUID> provisioned = executor.submit(() -> userProvisioningService.ensureUserExists(jwt(userId)));
            awaitBackendWaitingOnLock();   // our insert waits on the uncommitted users_pkey entry
            other.commit();

            assertThat(provisioned.get(TIMEOUT_SECONDS, TimeUnit.SECONDS)).isEqualTo(userId);
        }
        assertThat(usersWithSub(userId)).isEqualTo(1);
    }

    @Test
    void ensureUserExists_shouldCreateOneUser_whenFirstRequestsArriveConcurrently() throws Exception {
        UUID userId = UUID.randomUUID();
        Jwt jwt = jwt(userId);
        CyclicBarrier start = new CyclicBarrier(THREADS);
        List<Future<UUID>> results = new ArrayList<>();
        for (int i = 0; i < THREADS; i++) {
            results.add(executor.submit(() -> {
                start.await(TIMEOUT_SECONDS, TimeUnit.SECONDS);
                return userProvisioningService.ensureUserExists(jwt);
            }));
        }

        for (Future<UUID> result : results) {
            assertThat(result.get(TIMEOUT_SECONDS, TimeUnit.SECONDS)).isEqualTo(userId);
        }
        assertThat(usersWithSub(userId)).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject("select count(*) from lottery.user_profiles where user_id = ?",
                Integer.class, userId)).isEqualTo(1);
    }

    private static Jwt jwt(UUID userId) {
        return Jwt.withTokenValue("token").header("alg", "none").subject(userId.toString())
                .claim("email", userId + "@example.com").claim("email_verified", true).build();
    }

    private static void insertUser(Connection connection, UUID userId) throws Exception {
        for (String sql : List.of(
                "insert into lottery.users (id, keycloak_sub) values (?, ?)",
                "insert into lottery.user_profiles (user_id) values (?)",
                "insert into lottery.user_onboardings (user_id) values (?)")) {
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                statement.setObject(1, userId);
                if (sql.contains("keycloak_sub")) {
                    statement.setString(2, userId.toString());
                }
                statement.executeUpdate();
            }
        }
    }

    private int usersWithSub(UUID userId) {
        Integer count = jdbcTemplate.queryForObject("select count(*) from lottery.users where keycloak_sub = ?",
                Integer.class, userId.toString());
        return count == null ? 0 : count;
    }

    /** Polls pg_stat_activity until another backend waits on a lock, max 10 s. */
    private void awaitBackendWaitingOnLock() throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (System.nanoTime() < deadline) {
            Integer waiting = jdbcTemplate.queryForObject(
                    "select count(*) from pg_stat_activity where wait_event_type = 'Lock' and datname = current_database()",
                    Integer.class);
            if (waiting != null && waiting > 0) {
                return;
            }
            Thread.sleep(20);
        }
        throw new IllegalStateException("the provisioning insert never waited on the concurrent insert");
    }
}
