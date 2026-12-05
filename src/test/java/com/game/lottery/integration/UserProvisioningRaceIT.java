package com.game.lottery.integration;

import com.game.lottery.config.PhoneVerificationProperties;
import com.game.lottery.persistence.LockTimeouts;
import com.game.lottery.repository.UserProfileRepository;
import com.game.lottery.repository.UserRepository;
import com.game.lottery.security.ReauthGuard;
import com.game.lottery.service.UserProvisioningService;
import com.game.lottery.support.IntegrationTestBase;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.transaction.PlatformTransactionManager;

import javax.sql.DataSource;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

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
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private UserProfileRepository userProfileRepository;
    @Autowired
    private ApplicationEventPublisher eventPublisher;
    @Autowired
    private PhoneVerificationProperties phoneVerificationProperties;
    @Autowired
    private ReauthGuard reauthGuard;
    @Autowired
    private LockTimeouts lockTimeouts;
    @Autowired
    private PlatformTransactionManager transactionManager;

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
            insertUser(other, userId, userId.toString());

            Future<UUID> provisioned = executor.submit(() -> userProvisioningService.ensureUserExists(jwt(userId)));
            awaitBackendBlockedBy(backendPid(other));   // our insert waits on the uncommitted users_pkey entry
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

    @Test
    void ensureUserExists_shouldAnswer500ErrorResponse_whenRowWithTheSameIdBelongsToAnotherSubject() throws Exception {
        // Not a concurrent first request: the unique violation stays after the retry, because the row with
        // id = sub has another keycloak_sub (broken data). Domain exception, rendered as ErrorResponse JSON.
        UUID userId = UUID.randomUUID();
        try (Connection connection = dataSource.getConnection()) {
            insertUser(connection, userId, "other-" + userId);
        }

        mockMvc.perform(get("/api/v1/users/me").with(userJwt(userId)))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.status").value(500))
                .andExpect(jsonPath("$.error").value("INTERNAL_ERROR"))
                .andExpect(jsonPath("$.path").value("/api/v1/users/me"));
        assertThat(usersWithSub(userId)).isZero();
    }

    @Test
    void ensureUserExists_shouldKeepTheCommittedUser_whenConcurrentFirstRequestCommitsBetweenLookupAndInsert() {
        // The other first request commits after our lookup found nothing but before our insert: the insert must fail
        // with the unique violation the retry expects, and must not write our empty user over the committed one
        UUID userId = UUID.randomUUID();
        assertThat(userProvisioningService.ensureUserExists(jwt(userId))).isEqualTo(userId);
        jdbcTemplate.update("update lottery.user_profiles set country = 'UA' where user_id = ?", userId);

        assertThat(serviceWithStaleFirstLookup().ensureUserExists(jwt(userId))).isEqualTo(userId);

        assertThat(usersWithSub(userId)).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject("select country from lottery.user_profiles where user_id = ?",
                String.class, userId)).isEqualTo("UA");
    }

    /** A provisioning service whose first {@code findByKeycloakSub} misses, as if the row was committed just after. */
    private UserProvisioningService serviceWithStaleFirstLookup() {
        AtomicBoolean firstLookup = new AtomicBoolean(true);
        UserRepository stale = (UserRepository) Proxy.newProxyInstance(UserRepository.class.getClassLoader(),
                new Class<?>[] { UserRepository.class }, (proxy, method, args) -> {
                    if ("findByKeycloakSub".equals(method.getName()) && firstLookup.getAndSet(false)) {
                        return Optional.empty();
                    }
                    try {
                        return method.invoke(userRepository, args);
                    } catch (InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
        return new UserProvisioningService(stale, eventPublisher, phoneVerificationProperties, reauthGuard,
                userProfileRepository, lockTimeouts, transactionManager);
    }

    private static Jwt jwt(UUID userId) {
        return Jwt.withTokenValue("token").header("alg", "none").subject(userId.toString())
                .claim("email", userId + "@example.com").claim("email_verified", true).build();
    }

    private static void insertUser(Connection connection, UUID userId, String keycloakSub) throws Exception {
        for (String sql : List.of(
                "insert into lottery.users (id, keycloak_sub) values (?, ?)",
                "insert into lottery.user_profiles (user_id) values (?)",
                "insert into lottery.user_onboardings (user_id) values (?)")) {
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                statement.setObject(1, userId);
                if (sql.contains("keycloak_sub")) {
                    statement.setString(2, keycloakSub);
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

    private static int backendPid(Connection connection) throws Exception {
        try (PreparedStatement statement = connection.prepareStatement("select pg_backend_pid()");
                ResultSet rs = statement.executeQuery()) {
            rs.next();
            return rs.getInt(1);
        }
    }

    /**
     * Polls until a backend is blocked by {@code blockerPid} (our provisioning insert waiting on the uncommitted row of
     * the other connection), max 10 s. Any other lock wait in the database does not count, so the commit below can
     * only happen after our insert really ran into the concurrent one and the retry path is exercised.
     */
    private void awaitBackendBlockedBy(int blockerPid) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (System.nanoTime() < deadline) {
            Integer blocked = jdbcTemplate.queryForObject(
                    "select count(*) from pg_stat_activity where ? = any(pg_blocking_pids(pid))",
                    Integer.class, blockerPid);
            if (blocked != null && blocked > 0) {
                return;
            }
            Thread.sleep(20);
        }
        throw new IllegalStateException("the provisioning insert never waited on the concurrent insert");
    }
}
