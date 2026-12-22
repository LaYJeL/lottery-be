package com.game.lottery.integration;

import com.game.lottery.enums.ConversionStatus;
import com.game.lottery.model.AdvertiserNetwork;
import com.game.lottery.model.Conversion;
import com.game.lottery.service.network.CpxResearchProtocol;
import com.game.lottery.support.PostbackItSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.ResultActions;

import java.net.URI;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** CPX Research end to end: the survey wall URL a user gets, then the postbacks for the id in that URL. */
@TestPropertySource(properties = { "app.offerwall.cpx-research.enabled=true", "app.offerwall.cpx-research.app-id=16548" })
class CpxResearchPostbackIT extends PostbackItSupport {

    private static final String PATH = "/api/public/postback/cpxresearch";
    private static final String SECRET = "test-cpx-secret";
    /** On the allowlist seeded by migration 031. */
    private static final String CPX_IP = "157.90.97.92";
    private static final long POINTS_PER_USD = 700;

    private AdvertiserNetwork cpx;

    @BeforeEach
    void loadNetwork() {
        cpx = networkRepository.findByCode("cpxresearch").orElseThrow();
        setMode("ACTIVE"); // seeded in QUARANTINE until the postback format is checked in the CPX portal
    }

    @Test
    void completed_shouldWaitForAdminWithoutPoints_whenNetworkIsQuarantined() throws Exception {
        setMode("QUARANTINE");
        UUID userId = newUser();
        String transId = uniqueTx();

        callback(completed(transId, cpxUserId(userId), "1.00")).andExpect(status().isOk());

        assertThat(conversion(cpx.getId(), transId).getStatus()).isEqualTo(ConversionStatus.UNDER_REVIEW);
        assertThat(balance(userId).pending()).isZero();
    }

    @Test
    void offerwall_shouldOfferCpxResearchWithSignedPseudonymousUrl_whenConfigured() throws Exception {
        UUID userId = newUser();

        mockMvc.perform(get("/api/v1/offerwall/providers").with(userJwt(userId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].provider").value("cpxresearch"))
                .andExpect(jsonPath("$[0].name").value("CPX Research"));
        mockMvc.perform(get("/api/v1/offerwall/cpxresearch").with(userJwt(userId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.url").value(startsWith("https://offers.cpx-research.com/index.php?app_id=16548"
                        + "&ext_user_id=" + cpxUserId(userId) + "&secure_hash=")));
    }

    @Test
    void completed_shouldCreditOnce_whenSentTwice() throws Exception {
        UUID userId = newUser();
        String transId = uniqueTx();

        callback(completed(transId, cpxUserId(userId), "1.00")).andExpect(status().isOk())
                .andExpect(content().string("OK"));
        callback(completed(transId, cpxUserId(userId), "1.00")).andExpect(status().isOk());

        Conversion conversion = conversion(cpx.getId(), transId);
        assertThat(conversion.getStatus()).isEqualTo(ConversionStatus.PENDING);
        assertThat(conversion.getUserId()).isEqualTo(userId);
        assertThat(conversion.getRewardPoints()).isEqualTo(POINTS_PER_USD);
        assertThat(conversion.getHoldUntil()).isAfter(clock.instant().plus(Duration.ofDays(29)));
        assertThat(ledgerTransactions(conversion.getId())).isEqualTo(1);
        assertThat(balance(userId).pending()).isEqualTo(POINTS_PER_USD);
        assertThat(postbackRows("trans_id=" + transId)).hasSize(2)
                .allSatisfy(row -> assertThat((String) row.get("raw_query")).endsWith("&hash=***"));
    }

    @Test
    void canceled_shouldTakePointsBack_whenConversionWasCredited() throws Exception {
        UUID userId = newUser();
        String transId = uniqueTx();
        callback(completed(transId, cpxUserId(userId), "1.00")).andExpect(status().isOk());

        callback(canceled(transId, cpxUserId(userId))).andExpect(status().isOk());

        assertThat(conversion(cpx.getId(), transId).getStatus()).isEqualTo(ConversionStatus.REVERSED);
        assertThat(balance(userId).pending()).isZero();
    }

    @Test
    void completed_shouldNotCredit_whenCancellationArrivedFirst() throws Exception {
        UUID userId = newUser();
        String transId = uniqueTx();

        callback(canceled(transId, cpxUserId(userId))).andExpect(status().isOk());
        callback(completed(transId, cpxUserId(userId), "1.00")).andExpect(status().isOk());

        assertThat(conversion(cpx.getId(), transId).getStatus()).isEqualTo(ConversionStatus.REVERSED);
        assertThat(balance(userId).pending()).isZero();
    }

    @Test
    void callback_shouldReturn403_whenSourceIpIsNotCpx() throws Exception {
        String transId = uniqueTx();

        callbackFrom("203.0.113.7", completed(transId, cpxUserId(newUser()), "1.00"))
                .andExpect(status().isForbidden());

        Map<String, Object> row = singlePostbackRow("trans_id=" + transId);
        assertThat(row.get("processing_status")).isEqualTo("REJECTED_IP");
        assertThat(conversionCount(cpx.getId(), transId)).isZero();
    }

    @Test
    void callback_shouldReturn403_whenUserReplaysIframeHashAsPostback() throws Exception {
        String userId = cpxUserId(newUser());

        callback(completed(userId, userId, "20.00")).andExpect(status().isForbidden());

        assertThat(conversionCount(cpx.getId(), userId)).isZero();
    }

    @Test
    void completed_shouldBeUnknownUser_whenUidBelongsToAnotherNetwork() throws Exception {
        String transId = uniqueTx();

        callback(completed(transId, CpxResearchProtocol.toUserId(bitlabsUid(newUser())), "1.00"))
                .andExpect(status().isOk());

        assertThat(singlePostbackRow("trans_id=" + transId).get("processing_status")).isEqualTo("UNKNOWN_USER");
    }

    private void setMode(String mode) {
        jdbcTemplate.update("UPDATE lottery.advertiser_networks SET postback_mode = ? WHERE code = 'cpxresearch'",
                mode);
    }

    private String cpxUserId(UUID userId) {
        return CpxResearchProtocol.toUserId(identityService.getOrCreate(userId, cpx.getId()));
    }

    private static String completed(String transId, String userId, String usd) {
        return "status=1&trans_id=" + transId + "&user_id=" + userId + "&amount_local=700&amount_usd=" + usd
                + "&offer_id=55&type=complete&hash=" + CpxResearchProtocol.hash(transId, SECRET);
    }

    private static String canceled(String transId, String userId) {
        return "status=2&trans_id=" + transId + "&user_id=" + userId + "&amount_local=700&amount_usd=1.00"
                + "&offer_id=55&type=complete&hash=" + CpxResearchProtocol.hash(transId, SECRET);
    }

    private ResultActions callback(String query) throws Exception {
        return callbackFrom(CPX_IP, query);
    }

    private ResultActions callbackFrom(String remoteIp, String query) throws Exception {
        return mockMvc.perform(get(URI.create(PATH + "?" + query)).with(request -> {
            request.setRemoteAddr(remoteIp);
            return request;
        }));
    }
}
