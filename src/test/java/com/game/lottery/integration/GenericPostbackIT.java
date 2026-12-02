package com.game.lottery.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.game.lottery.config.NetworksProperties;
import com.game.lottery.enums.ConversionStatus;
import com.game.lottery.model.Conversion;
import com.game.lottery.service.postback.HmacUtils;
import com.game.lottery.support.PostbackItSupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * GENERIC (direct affiliate) postbacks end to end (spec 12.3): network and offer created through the admin API, the
 * click through the user API, then signed postbacks. Network codes and secrets are random per test; secrets are
 * registered in {@link NetworksProperties} at runtime (the resolver reads them on every request).
 */
class GenericPostbackIT extends PostbackItSupport {

    private static final String TOKEN_SOURCE_IP = "10.20.30.40";
    private static final long OFFER_REWARD = 1000;

    @Autowired
    private NetworksProperties networksProperties;
    @Autowired
    private ObjectMapper objectMapper;

    private final UUID adminId = UUID.randomUUID();
    private final List<String> registeredSecrets = new ArrayList<>();

    @AfterEach
    void removeSecrets() {
        registeredSecrets.forEach(networksProperties.getSecrets()::remove);
    }

    @Test
    void approvedPostback_shouldCreditLinkedConversion_andSecondConversionOfClickGoesToReview() throws Exception {
        Network network = createNetwork("HMAC_SHA256", List.of());
        UUID offerId = createOffer(network.id());
        UUID userId = UUID.randomUUID();
        UUID clickId = click(userId, offerId);
        String txn = uniqueTx();

        hmacPostback(network, "click_id=" + clickId + "&txn_id=" + txn + "&payout=3.00&status=approved")
                .andExpect(status().isOk()).andExpect(content().string("OK"));

        Conversion conversion = conversion(network.id(), txn);
        assertThat(conversion.getStatus()).isEqualTo(ConversionStatus.PENDING);
        assertThat(conversion.getUserId()).isEqualTo(userId);
        assertThat(conversion.getClickId()).isEqualTo(clickId);
        assertThat(conversionOfferId(conversion.getId())).isEqualTo(offerId);
        assertThat(conversion.getOfferName()).isEqualTo("IT offer");
        assertThat(conversion.getPayoutAmount()).isEqualByComparingTo("3.0000");
        // computed 3.00 USD x 1000 x 0.7 = 2100, capped by the offer's 1000
        assertThat(conversion.getRewardPoints()).isEqualTo(OFFER_REWARD);
        assertThat(balance(userId).pending()).isEqualTo(OFFER_REWARD);

        String second = uniqueTx();
        hmacPostback(network, "click_id=" + clickId + "&txn_id=" + second + "&status=approved")
                .andExpect(status().isOk());

        Conversion capped = conversion(network.id(), second);
        assertThat(capped.getStatus()).isEqualTo(ConversionStatus.UNDER_REVIEW);
        assertThat(capped.getReviewReason()).isEqualTo("click conversion cap reached");
        assertThat(ledgerTransactions(capped.getId())).isZero();
        assertThat(balance(userId).pending()).isEqualTo(OFFER_REWARD);
    }

    @Test
    void postback_shouldReturnUnknownClick_whenClickBelongsToAnotherNetwork() throws Exception {
        Network network = createNetwork("HMAC_SHA256", List.of());
        Network other = createNetwork("HMAC_SHA256", List.of());
        UUID foreignClick = click(UUID.randomUUID(), createOffer(other.id()));
        String txn = uniqueTx();

        hmacPostback(network, "click_id=" + foreignClick + "&txn_id=" + txn + "&status=approved")
                .andExpect(status().isOk());

        Map<String, Object> row = singlePostbackRow("txn_id=" + txn);
        assertThat(row.get("processing_status")).isEqualTo("UNKNOWN_CLICK");
        assertThat(row.get("error_message")).isEqualTo("click belongs to another network");
        assertThat(conversionCount(network.id(), txn)).isZero();
    }

    @Test
    void pendingStatus_shouldBeIgnored_andRejectedAfterApprovalReverses() throws Exception {
        Network network = createNetwork("HMAC_SHA256", List.of());
        UUID userId = UUID.randomUUID();
        UUID clickId = click(userId, createOffer(network.id()));
        String txn = uniqueTx();

        hmacPostback(network, "click_id=" + clickId + "&txn_id=" + txn + "&status=pending")
                .andExpect(status().isOk());
        assertThat(singlePostbackRow("txn_id=" + txn).get("processing_status")).isEqualTo("IGNORED");
        assertThat(conversionCount(network.id(), txn)).isZero();

        hmacPostback(network, "click_id=" + clickId + "&txn_id=" + txn + "&status=approved")
                .andExpect(status().isOk());
        hmacPostback(network, "click_id=" + clickId + "&txn_id=" + txn + "&status=rejected")
                .andExpect(status().isOk());

        Conversion conversion = conversion(network.id(), txn);
        assertThat(conversion.getStatus()).isEqualTo(ConversionStatus.REVERSED);
        assertThat(balance(userId).pending()).isZero();
        assertThat(ledgerTransactions(conversion.getId(), "CONVERSION_REVERSAL_PENDING")).isEqualTo(1);
    }

    @Test
    void invalidSignature_shouldReturn403() throws Exception {
        Network network = createNetwork("HMAC_SHA256", List.of());
        String txn = uniqueTx();
        String query = "click_id=" + UUID.randomUUID() + "&txn_id=" + txn + "&status=approved";

        mockMvc.perform(get(URI.create(path(network) + "?" + query + "&sig=" + "0".repeat(64))))
                .andExpect(status().isForbidden()).andExpect(content().string("FORBIDDEN"));
    }

    @Test
    void tokenNetwork_shouldRedactTokenInRawLog_andAcceptPost() throws Exception {
        Network network = createNetwork("TOKEN", List.of(TOKEN_SOURCE_IP));
        UUID userId = UUID.randomUUID();
        UUID clickId = click(userId, createOffer(network.id()));
        String txn = uniqueTx();

        mockMvc.perform(post(URI.create(path(network) + "?click_id=" + clickId + "&txn_id=" + txn
                        + "&status=approved&token=" + network.secret())).with(request -> {
                            request.setRemoteAddr(TOKEN_SOURCE_IP);
                            return request;
                        }))
                .andExpect(status().isOk());

        Map<String, Object> row = singlePostbackRow("txn_id=" + txn);
        assertThat(row.get("processing_status")).isEqualTo("APPLIED");
        assertThat((String) row.get("raw_query")).contains("token=***").doesNotContain(network.secret());
        assertThat(conversion(network.id(), txn).getStatus()).isEqualTo(ConversionStatus.PENDING);
    }

    private ResultActions hmacPostback(Network network, String query) throws Exception {
        String url = PUBLIC_BASE + path(network) + "?" + query;
        String signed = query + "&sig=" + HmacUtils.hmacHex(HmacUtils.HMAC_SHA256, network.secret(), url);
        return mockMvc.perform(get(URI.create(path(network) + "?" + signed)));
    }

    private static String path(Network network) {
        return "/api/public/postback/" + network.code();
    }

    private Network createNetwork(String signatureMode, List<String> allowedIps) throws Exception {
        String code = "g" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        String secretRef = "s" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        String secret = UUID.randomUUID().toString().replace("-", "");
        networksProperties.getSecrets().put(secretRef, secret);
        registeredSecrets.add(secretRef);
        String body = """
                {"code":"%s","name":"IT generic","adapterType":"GENERIC","secretRef":"%s","allowedIps":%s,
                 "payoutCurrency":"USD","platformMargin":0.3,"holdDays":7,"maxPayoutPerConversion":50.0,
                 "postbackMode":"ACTIVE","active":true,
                 "postbackConfig":{"clickIdParam":"click_id","txnIdParam":"txn_id","payoutParam":"payout",
                   "currencyParam":null,"statusParam":"status","approvedValues":["approved"],
                   "pendingValues":["pending"],"reversedValues":["rejected"],"signatureMode":"%s",
                   "signatureParam":"%s","redactParams":[]}}
                """.formatted(code, secretRef, objectMapper.writeValueAsString(allowedIps), signatureMode,
                "TOKEN".equals(signatureMode) ? "token" : "sig");
        String response = mockMvc.perform(post("/api/v1/admin/networks").contentType(MediaType.APPLICATION_JSON)
                        .content(body).with(adminJwt(adminId)))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        JsonNode json = objectMapper.readTree(response);
        assertThat(json.get("secretConfigured").asBoolean()).isTrue();
        return new Network(UUID.fromString(json.get("id").asText()), code, secret);
    }

    private UUID createOffer(UUID networkId) throws Exception {
        String body = """
                {"networkId":"%s","externalId":"%s","title":"IT offer",
                 "trackingUrlTemplate":"https://track.example.com/c?cid={click_id}","payout":2.00,
                 "rewardPoints":%d}
                """.formatted(networkId, "ext-" + UUID.randomUUID(), OFFER_REWARD);
        String response = mockMvc.perform(post("/api/v1/admin/offers").contentType(MediaType.APPLICATION_JSON)
                        .content(body).with(adminJwt(adminId)))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return UUID.fromString(objectMapper.readTree(response).get("id").asText());
    }

    private UUID click(UUID userId, UUID offerId) throws Exception {
        String response = mockMvc.perform(post("/api/v1/offers/" + offerId + "/click").with(userJwt(userId)))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        JsonNode json = objectMapper.readTree(response);
        UUID clickId = UUID.fromString(json.get("clickId").asText());
        assertThat(json.get("redirectUrl").asText()).isEqualTo("https://track.example.com/c?cid=" + clickId);
        return clickId;
    }

    private UUID conversionOfferId(UUID conversionId) {
        return jdbcTemplate.queryForObject("SELECT offer_id FROM lottery.conversions WHERE id = ?", UUID.class,
                conversionId);
    }

    private record Network(UUID id, String code, String secret) {
    }
}
