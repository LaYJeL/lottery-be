package com.game.lottery.integration;

import com.game.lottery.exception.SmsDeliveryException;
import com.game.lottery.model.UserOnboarding;
import com.game.lottery.service.SmsService;
import com.game.lottery.support.IntegrationTestBase;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import jakarta.persistence.EntityManager;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Spec 4.8 / 12.3: OTP phone verification end to end with a capturing SMS stub, plus the admin override (4.8 step 6).
 */
@Import(PhoneVerificationIT.CapturingSmsConfiguration.class)
class PhoneVerificationIT extends IntegrationTestBase {

    private static final String SEND = "/api/v1/users/me/verification/phone/send";
    private static final String CONFIRM = "/api/v1/users/me/verification/phone/confirm";
    private static final long LOCK_WAIT_SECONDS = 4;
    private static final long LOCK_POLL_MILLIS = 20;

    @Autowired
    private CapturingSmsService sms;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private DataSource dataSource;
    @Autowired
    private PlatformTransactionManager transactionManager;
    @Autowired
    private EntityManager entityManager;

    private String phone;

    @BeforeEach
    void setUp() {
        phone = randomPhone();
    }

    @Test
    void send_shouldStoreCodeBoundToE164Number_whenProfileHasPhone() throws Exception {
        UUID user = UUID.randomUUID();
        setPhone(user, nationalFormat(phone));

        send(user).andExpect(status().isOk());

        Map<String, Object> row = jdbcTemplate.queryForMap("""
                SELECT phone_e164, consumed_at, attempts FROM lottery.verification_codes
                WHERE user_id = ? AND type = 'PHONE_VERIFY' ORDER BY created_at DESC LIMIT 1""", user);
        assertThat(row.get("phone_e164")).isEqualTo(phone);
        assertThat(row.get("consumed_at")).isNull();
        assertThat(sms.lastCodeFor(phone)).matches("\\d{6}");
    }

    @Test
    void confirm_shouldVerifyAndBindNumber_whenCodeMatches() throws Exception {
        UUID user = UUID.randomUUID();
        setPhone(user, phone);
        send(user).andExpect(status().isOk());

        confirm(user, sms.lastCodeFor(phone)).andExpect(status().isOk());

        assertThat(phoneVerified(user)).isTrue();
        assertThat(jdbcTemplate.queryForObject("""
                SELECT method FROM lottery.phone_verifications WHERE phone_e164 = ? AND released_at IS NULL""",
                String.class, phone)).isEqualTo("OTP");
    }

    @Test
    void confirm_shouldReject_whenPhoneChangedAfterSending() throws Exception {
        UUID user = UUID.randomUUID();
        setPhone(user, phone);
        send(user).andExpect(status().isOk());
        String code = sms.lastCodeFor(phone);

        setPhone(user, randomPhone());

        confirm(user, code)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("VERIFICATION_CODE_INVALID"));
        assertThat(phoneVerified(user)).isFalse();
    }

    /**
     * A confirm of the old number that commits while a phone change is running must not leave the new number marked
     * verified: the profile update waits for the confirm's profile row lock and then resets the flag.
     */
    @Test
    void updateProfile_shouldResetFlag_whenConfirmOfOldNumberCommitsDuringPhoneChange() throws Exception {
        UUID user = UUID.randomUUID();
        setPhone(user, phone);
        String newPhone = randomPhone();

        CompletableFuture<Integer> phoneChange;
        try (Connection confirm = dataSource.getConnection()) {
            // What confirmPhoneVerification does: profile row lock, then the flag, not committed yet
            confirm.setAutoCommit(false);
            try (PreparedStatement lock = confirm.prepareStatement(
                    "SELECT user_id FROM lottery.user_profiles WHERE user_id = ? FOR UPDATE");
                    PreparedStatement flag = confirm.prepareStatement(
                            "UPDATE lottery.user_onboardings SET phone_verified = TRUE WHERE user_id = ?")) {
                lock.setObject(1, user);
                lock.executeQuery().close();
                flag.setObject(1, user);
                flag.executeUpdate();
            }
            phoneChange = CompletableFuture.supplyAsync(() -> {
                try {
                    return mockMvc.perform(put("/api/v1/users/me").with(userJwt(user))
                                    .contentType(MediaType.APPLICATION_JSON)
                                    .content("{\"phoneNumber\":\"" + newPhone + "\"}"))
                            .andReturn().getResponse().getStatus();
                } catch (Exception ex) {
                    throw new IllegalStateException(ex);
                }
            });
            awaitLockWaiter();
            confirm.commit();
        }

        assertThat(phoneChange.get(LOCK_WAIT_SECONDS, TimeUnit.SECONDS)).isEqualTo(200);
        assertThat(jdbcTemplate.queryForObject("SELECT phone FROM lottery.user_profiles WHERE user_id = ?",
                String.class, user)).isEqualTo(newPhone);
        assertThat(phoneVerified(user)).isFalse();
    }

    /**
     * A profile save without a phone must not write back a stale phone_verified: when a confirm commits between the
     * save's read of the onboarding row and its flush, only the checklist flag that changed may be written.
     */
    @Test
    void onboardingUpdate_shouldKeepConcurrentPhoneFlag_whenOtherChecklistFlagChanges() throws Exception {
        UUID user = UUID.randomUUID();
        setPhone(user, phone);
        assertThat(phoneVerified(user)).isFalse();

        new TransactionTemplate(transactionManager).executeWithoutResult(tx -> {
            UserOnboarding onboarding = entityManager.find(UserOnboarding.class, user);
            assertThat(onboarding.isPhoneVerified()).isFalse();
            // A confirm commits on another connection after the row was read ...
            try (Connection confirm = dataSource.getConnection()) {
                confirm.setAutoCommit(true);
                try (PreparedStatement flag = confirm.prepareStatement(
                        "UPDATE lottery.user_onboardings SET phone_verified = TRUE WHERE user_id = ?")) {
                    flag.setObject(1, user);
                    flag.executeUpdate();
                }
            } catch (java.sql.SQLException ex) {
                throw new IllegalStateException(ex);
            }
            // ... and then this transaction flips an unrelated checklist flag
            onboarding.setFirstNamePresent(!onboarding.isFirstNamePresent());
        });

        assertThat(phoneVerified(user)).isTrue();
    }

    @Test
    void secondUser_shouldGet409_whenNumberAlreadyVerifiedByAnotherAccount() throws Exception {
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        setPhone(first, phone);
        setPhone(second, phone);
        // The second user's code is sent before the first user verifies the number ...
        send(second).andExpect(status().isOk());
        String secondCode = sms.lastCodeFor(phone);
        send(first).andExpect(status().isOk());
        confirm(first, sms.lastCodeFor(phone)).andExpect(status().isOk());

        // ... so it is refused at confirm, and any new send is refused too
        confirm(second, secondCode)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("PHONE_ALREADY_IN_USE"));
        send(second)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("PHONE_ALREADY_IN_USE"));
        assertThat(phoneVerified(second)).isFalse();
    }

    @Test
    void send_shouldReturn429WithRetryAfter_whenFourthSendWithinAnHour() throws Exception {
        UUID user = UUID.randomUUID();
        setPhone(user, phone);
        for (int i = 0; i < 3; i++) {
            send(user).andExpect(status().isOk());
        }

        send(user)
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists(HttpHeaders.RETRY_AFTER))
                .andExpect(jsonPath("$.error").value("RATE_LIMITED"));
        // Earlier codes are superseded, not deleted
        assertThat(jdbcTemplate.queryForObject("""
                SELECT count(*) FROM lottery.verification_codes
                WHERE user_id = ? AND type = 'PHONE_VERIFY' AND consumed_at IS NOT NULL""", Long.class, user))
                .isEqualTo(2);
    }

    @Test
    void send_shouldReturn502AndAllowResend_whenProviderRefusesTheSms() throws Exception {
        UUID user = UUID.randomUUID();
        setPhone(user, phone);
        sms.failNext = true;

        send(user)
                .andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.error").value("SMS_DELIVERY_FAILED"))
                .andExpect(jsonPath("$.message").value(not(containsString("refused"))));

        send(user).andExpect(status().isOk());
        confirm(user, sms.lastCodeFor(phone)).andExpect(status().isOk());
        assertThat(phoneVerified(user)).isTrue();
    }

    @Test
    void send_shouldReturn400_whenPhoneIsNotUkrainian() throws Exception {
        UUID user = UUID.randomUUID();
        setPhone(user, "+48501234567");

        send(user)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("PHONE_COUNTRY_NOT_SUPPORTED"));
    }

    @Test
    void adminOverride_shouldBindAndReleaseNumberWithAuditTrail_whenAdminDecides() throws Exception {
        UUID user = UUID.randomUUID();
        UUID admin = UUID.randomUUID();
        setPhone(user, phone);

        override(admin, user, true, "called the number")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.phoneVerified").value(true))
                .andExpect(jsonPath("$.phone").value(phone.substring(0, 4) + "*****" + phone.substring(11)));
        assertThat(phoneVerified(user)).isTrue();
        assertThat(jdbcTemplate.queryForObject("""
                SELECT verified_by FROM lottery.phone_verifications
                WHERE phone_e164 = ? AND released_at IS NULL AND method = 'ADMIN'""", UUID.class, phone))
                .isEqualTo(admin);

        override(admin, user, false, "fraud review").andExpect(status().isOk());
        assertThat(phoneVerified(user)).isFalse();
        assertThat(jdbcTemplate.queryForObject("""
                SELECT count(*) FROM lottery.phone_verifications WHERE phone_e164 = ? AND released_at IS NULL""",
                Long.class, phone)).isZero();
        assertThat(jdbcTemplate.queryForList("""
                SELECT reason FROM lottery.admin_audit_log
                WHERE action = 'PHONE_VERIFICATION_OVERRIDE' AND entity_type = 'USER' AND entity_id = ?
                  AND actor_id = ? ORDER BY created_at""", String.class, user, admin))
                .containsExactly("called the number", "fraud review");
    }

    @Test
    void adminOverrideFalse_shouldReleaseOldNumbersToo_soANewOwnerCanVerifyThem() throws Exception {
        UUID oldOwner = UUID.randomUUID();
        UUID newOwner = UUID.randomUUID();
        UUID admin = UUID.randomUUID();
        String laterPhone = randomPhone();
        setPhone(oldOwner, phone);
        override(admin, oldOwner, true, "called the number").andExpect(status().isOk());
        // The binding of the old number survives the phone change (spec 4.8 step 3)
        setPhone(oldOwner, laterPhone);
        override(admin, oldOwner, true, "called the new number").andExpect(status().isOk());
        setPhone(newOwner, phone);
        override(admin, newOwner, true, "number recycled")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("PHONE_ALREADY_IN_USE"));

        override(admin, oldOwner, false, "number reassigned by the carrier").andExpect(status().isOk());

        assertThat(jdbcTemplate.queryForObject("""
                SELECT count(*) FROM lottery.phone_verifications WHERE user_id = ? AND released_at IS NULL""",
                Long.class, oldOwner)).isZero();
        Map<String, Object> audit = jdbcTemplate.queryForMap("""
                SELECT jsonb_array_length(after_state -> 'releasedPhones') AS released,
                       (after_state -> 'releasedPhones')::text AS phones
                FROM lottery.admin_audit_log
                WHERE action = 'PHONE_VERIFICATION_OVERRIDE' AND entity_id = ? AND reason = ?""",
                oldOwner, "number reassigned by the carrier");
        assertThat(audit.get("released")).isEqualTo(2);
        assertThat((String) audit.get("phones")).contains(phone.substring(0, 4) + "*****" + phone.substring(11))
                .doesNotContain(phone).doesNotContain(laterPhone);
        override(admin, newOwner, true, "number recycled")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.phoneVerified").value(true));
        assertThat(phoneVerified(newOwner)).isTrue();
    }

    @Test
    void adminOverride_shouldReturn403_whenAdminTargetsThemselves() throws Exception {
        UUID admin = UUID.randomUUID();
        setPhone(admin, phone);

        override(admin, admin, true, "self")
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("SELF_ACTION_FORBIDDEN"));
    }

    // ---------------------------------------------------------------------------------------------------------

    private void setPhone(UUID user, String phoneNumber) throws Exception {
        mockMvc.perform(put("/api/v1/users/me").with(userJwt(user))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"phoneNumber\":\"" + phoneNumber + "\"}"))
                .andExpect(status().isOk());
    }

    private ResultActions send(UUID user) throws Exception {
        return mockMvc.perform(post(SEND).with(userJwt(user)));
    }

    private ResultActions confirm(UUID user, String code) throws Exception {
        return mockMvc.perform(post(CONFIRM).with(userJwt(user))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"code\":\"" + code + "\"}"));
    }

    private ResultActions override(UUID admin, UUID user, boolean verified, String reason) throws Exception {
        return mockMvc.perform(put("/api/v1/admin/users/" + user + "/phone-verification").with(adminJwt(admin))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"verified\":" + verified + ",\"reason\":\"" + reason + "\"}"));
    }

    /** Waits until some backend of this database waits on a lock (the phone change blocked on the profile row). */
    private void awaitLockWaiter() throws InterruptedException {
        Instant deadline = Instant.now().plus(Duration.ofSeconds(LOCK_WAIT_SECONDS));
        while (Instant.now().isBefore(deadline)) {
            Long waiting = jdbcTemplate.queryForObject("""
                    SELECT count(*) FROM pg_stat_activity
                    WHERE datname = current_database() AND wait_event_type = 'Lock'""", Long.class);
            if (waiting != null && waiting > 0) {
                return;
            }
            Thread.sleep(LOCK_POLL_MILLIS);
        }
        throw new AssertionError("the phone change never waited on the profile row lock");
    }

    private boolean phoneVerified(UUID user) {
        return Boolean.TRUE.equals(jdbcTemplate.queryForObject(
                "SELECT phone_verified FROM lottery.user_onboardings WHERE user_id = ?", Boolean.class, user));
    }

    /** A random Ukrainian mobile number in E.164 ({@code +38050XXXXXXX}); unique per test. */
    private static String randomPhone() {
        return "+38050" + ThreadLocalRandom.current().nextInt(1_000_000, 10_000_000);
    }

    /** {@code +380501234567} as typed by a user: {@code 050 123 45 67}. */
    private static String nationalFormat(String e164) {
        String national = "0" + e164.substring(4);
        return national.substring(0, 3) + " " + national.substring(3, 6) + " " + national.substring(6, 8) + " "
                + national.substring(8);
    }

    /** Records the last OTP sent to each number; replaces the real (disabled) SMS sender. */
    static class CapturingSmsService implements SmsService {

        private static final Pattern CODE = Pattern.compile("(\\d{6})");
        private final Map<String, String> lastCodes = new ConcurrentHashMap<>();

        /** Set by a test to make the provider refuse the next SMS. */
        private volatile boolean failNext;

        @Override
        public void sendSms(String phoneNumber, String message, String requestId) {
            if (failNext) {
                failNext = false;
                throw new SmsDeliveryException("refused by the test provider");
            }
            Matcher matcher = CODE.matcher(message);
            assertThat(matcher.find()).as("SMS contains a 6-digit code").isTrue();
            lastCodes.put(phoneNumber, matcher.group(1));
        }

        String lastCodeFor(String phoneNumber) {
            return lastCodes.get(phoneNumber);
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class CapturingSmsConfiguration {

        @Bean
        @Primary
        CapturingSmsService capturingSmsService() {
            return new CapturingSmsService();
        }
    }
}
