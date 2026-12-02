package com.game.lottery.service.postback.adapter;

import com.game.lottery.enums.GenericSignatureMode;
import com.game.lottery.enums.NetworkAdapterType;
import com.game.lottery.enums.PostbackEventKind;
import com.game.lottery.model.AdvertiserNetwork;
import com.game.lottery.model.GenericPostbackConfig;
import com.game.lottery.service.postback.HmacUtils;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class GenericPostbackAdapterTest {

    private static final String SECRET = "generic-secret";
    private static final String BASE = "http://localhost/api/public/postback/admitad";
    private static final UUID CLICK = UUID.fromString("0b6d3b8e-6f43-4c47-9a4e-2f1f3c0d9a11");

    private final GenericPostbackAdapter adapter = new GenericPostbackAdapter();

    @Test
    void verifySignature_shouldAcceptHmacOverUrlWithoutSignature_whenSignatureIsLast() {
        AdvertiserNetwork network = network(hmacConfig());
        assertThat(adapter.verifySignature(request(signed("click_id=" + CLICK + "&txn_id=t1")), network, SECRET))
                .isTrue();
    }

    @Test
    void verifySignature_shouldAcceptSignatureAsOnlyParam() {
        String url = BASE + "?sig=" + HmacUtils.hmacHex(HmacUtils.HMAC_SHA256, SECRET, BASE);
        assertThat(adapter.verifySignature(request(url), network(hmacConfig()), SECRET)).isTrue();
    }

    @Test
    void verifySignature_shouldReturnFalse_whenParamFollowsSignatureOrTampered() {
        AdvertiserNetwork network = network(hmacConfig());
        String url = signed("click_id=" + CLICK + "&txn_id=t1&payout=1.00");
        assertThat(adapter.verifySignature(request(url + "&payout=99"), network, SECRET)).isFalse();
        assertThat(adapter.verifySignature(request(url.replace("payout=1.00", "payout=9.00")), network, SECRET))
                .isFalse();
        assertThat(adapter.verifySignature(request(BASE + "?txn_id=t1"), network, SECRET)).isFalse();
    }

    @Test
    void verifySignature_shouldCompareToken_whenTokenMode() {
        AdvertiserNetwork network = network(tokenConfig());
        assertThat(adapter.verifySignature(request(BASE + "?txn_id=t1&token=" + SECRET), network, SECRET)).isTrue();
        assertThat(adapter.verifySignature(request(BASE + "?txn_id=t1&token=wrong"), network, SECRET)).isFalse();
        assertThat(adapter.verifySignature(request(BASE + "?txn_id=t1"), network, SECRET)).isFalse();
        assertThat(adapter.verifySignature(request(BASE + "?txn_id=t1&token=" + SECRET + "&token=" + SECRET),
                network, SECRET)).isFalse();
    }

    @Test
    void redactedQuery_shouldReplaceTokenAndRedactParams() {
        GenericPostbackConfig config = new GenericPostbackConfig("click_id", "txn_id", "payout", null, "status",
                List.of("approved"), List.of(), List.of("rejected"), GenericSignatureMode.TOKEN, "token",
                List.of("email"));
        String redacted = adapter.redactedQuery(request(BASE + "?txn_id=t1&token=" + SECRET + "&email=a%40b.c&x=1"),
                network(config));
        assertThat(redacted).isEqualTo("txn_id=t1&token=***&email=***&x=1").doesNotContain(SECRET);
    }

    @Test
    void redactedQuery_shouldKeepHmacSignature_whenHmacMode() {
        String url = signed("txn_id=t1");
        assertThat(adapter.redactedQuery(request(url), network(hmacConfig())))
                .isEqualTo(url.substring(url.indexOf('?') + 1));
    }

    @Test
    void parse_shouldReturnCredit_whenApprovedStatus() {
        ParsedPostback parsed = adapter.parse(request(signed("click_id=" + CLICK
                + "&txn_id=t1&payout=1.23456&currency=EUR&status=APPROVED")), network(hmacConfig()));

        assertThat(parsed.kind()).isEqualTo(PostbackEventKind.CREDIT);
        assertThat(parsed.providerEventKey()).isEqualTo("CREDIT:t1");
        assertThat(parsed.conversionRef()).isEqualTo("t1");
        assertThat(parsed.clickId()).isEqualTo(CLICK);
        assertThat(parsed.payoutAmount()).isEqualByComparingTo("1.2346");
        assertThat(parsed.payoutCurrency()).isEqualTo("EUR");
        assertThat(parsed.rawType()).isEqualTo("APPROVED");
        assertThat(parsed.userRef()).isNull();
    }

    @Test
    void parse_shouldReturnCredit_whenNoStatusParamConfigured() {
        GenericPostbackConfig config = new GenericPostbackConfig("click_id", "txn_id", null, null, null, List.of(),
                List.of(), List.of(), GenericSignatureMode.HMAC_SHA256, "sig", List.of());
        ParsedPostback parsed = adapter.parse(request(signed("click_id=" + CLICK + "&txn_id=t1")), network(config));
        assertThat(parsed.kind()).isEqualTo(PostbackEventKind.CREDIT);
        assertThat(parsed.payoutAmount()).isNull();
    }

    @Test
    void parse_shouldMapStatuses_whenConfigured() {
        AdvertiserNetwork network = network(hmacConfig());
        ParsedPostback reversed = adapter.parse(request(signed("txn_id=t1&payout=-1&status=Rejected")), network);
        assertThat(reversed.kind()).isEqualTo(PostbackEventKind.REVERSAL);
        assertThat(reversed.conversionRef()).isEqualTo("t1");
        assertThat(reversed.providerEventKey()).isEqualTo("REVERSAL:t1");

        ParsedPostback pending = adapter.parse(request(signed("txn_id=t1&status=pending")), network);
        assertThat(pending.kind()).isEqualTo(PostbackEventKind.IGNORE);
        assertThat(pending.reason()).isEqualTo("network pending");
        assertThat(pending.conversionRef()).isNull();

        ParsedPostback unknown = adapter.parse(request(signed("txn_id=t1&status=weird")), network);
        assertThat(unknown.kind()).isEqualTo(PostbackEventKind.IGNORE);
        assertThat(unknown.reason()).isEqualTo("unknown status");
    }

    @Test
    void parse_shouldReturnCreditWithoutClick_whenClickIdNotUuid() {
        ParsedPostback parsed = adapter.parse(request(signed("click_id=not-a-uuid&txn_id=t1&status=approved")),
                network(hmacConfig()));
        assertThat(parsed.kind()).isEqualTo(PostbackEventKind.CREDIT);
        assertThat(parsed.clickId()).isNull();
    }

    @Test
    void parse_shouldIgnoreZeroPayoutAndRejectNegativeApproval() {
        AdvertiserNetwork network = network(hmacConfig());
        assertThat(adapter.parse(request(signed("txn_id=t1&payout=0&status=approved")), network).kind())
                .isEqualTo(PostbackEventKind.IGNORE);
        assertThatThrownBy(() -> adapter.parse(request(signed("txn_id=t1&payout=-1&status=approved")), network))
                .isInstanceOf(InvalidPostbackException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = { "click_id", "txn_id", "payout", "currency", "status", "sig" })
    void parse_shouldThrowInvalid_whenSecurityParamDuplicated(String name) {
        String query = "click_id=" + CLICK + "&txn_id=t1&payout=1&currency=USD&status=approved&" + name + "=x";
        assertThatThrownBy(() -> adapter.parse(request(signed(query)), network(hmacConfig())))
                .isInstanceOf(InvalidPostbackException.class).hasMessage("duplicate parameter " + name);
    }

    @Test
    void parse_shouldThrowInvalid_whenTxnMissingOrValuesMalformed() {
        AdvertiserNetwork network = network(hmacConfig());
        assertThatThrownBy(() -> adapter.parse(request(signed("click_id=" + CLICK)), network))
                .isInstanceOf(InvalidPostbackException.class);
        assertThatThrownBy(() -> adapter.parse(request(signed("txn_id=t1&payout=1e2")), network))
                .isInstanceOf(InvalidPostbackException.class);
        assertThatThrownBy(() -> adapter.parse(request(signed("txn_id=t1&currency=usd")), network))
                .isInstanceOf(InvalidPostbackException.class);
    }

    @Test
    void parse_shouldIgnoreTokenParam_whenTokenMode() {
        ParsedPostback parsed = adapter.parse(request(BASE + "?click_id=" + CLICK + "&txn_id=t9&token=" + SECRET),
                network(tokenConfig()));
        assertThat(parsed.kind()).isEqualTo(PostbackEventKind.CREDIT);
        assertThat(parsed.conversionRef()).isEqualTo("t9");
    }

    @Test
    void supportsMethod_shouldAllowGetAndPost() {
        assertThat(adapter.supportsMethod("GET")).isTrue();
        assertThat(adapter.supportsMethod("POST")).isTrue();
        assertThat(adapter.supportsMethod("PUT")).isFalse();
    }

    private static GenericPostbackConfig hmacConfig() {
        return new GenericPostbackConfig("click_id", "txn_id", "payout", "currency", "status",
                List.of("approved", "1"), List.of("pending", "0"), List.of("rejected", "-1"),
                GenericSignatureMode.HMAC_SHA256, "sig", List.of());
    }

    private static GenericPostbackConfig tokenConfig() {
        return new GenericPostbackConfig("click_id", "txn_id", null, null, null, List.of(), List.of(), List.of(),
                GenericSignatureMode.TOKEN, "token", List.of());
    }

    private static AdvertiserNetwork network(GenericPostbackConfig config) {
        return AdvertiserNetwork.builder().id(UUID.randomUUID()).code("admitad")
                .adapterType(NetworkAdapterType.GENERIC).postbackConfig(config).build();
    }

    private static String signed(String query) {
        String url = BASE + "?" + query;
        return url + "&sig=" + HmacUtils.hmacHex(HmacUtils.HMAC_SHA256, SECRET, url);
    }

    private static PostbackRequest request(String url) {
        int q = url.indexOf('?');
        return new PostbackRequest("admitad", "GET", url, q < 0 ? null : url.substring(q + 1), "1.2.3.4", null);
    }
}
