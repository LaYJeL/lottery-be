package com.game.lottery.service.postback.adapter;

import com.game.lottery.enums.NetworkAdapterType;
import com.game.lottery.enums.PostbackEventKind;
import com.game.lottery.model.AdvertiserNetwork;
import com.game.lottery.service.postback.HmacUtils;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.ObjectProvider;

import java.math.BigDecimal;
import java.util.UUID;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class BitLabsPostbackAdapterTest {

    private static final String SECRET = "test-secret";
    private static final String BASE = "http://localhost/api/public/postback/bitlabs";
    private static final String UID = "4fK9a0b1c2d3e4f5g6h7i8";

    private final MeterRegistry meterRegistry = new SimpleMeterRegistry();
    private final AdvertiserNetwork network = AdvertiserNetwork.builder().id(UUID.randomUUID()).code("bitlabs")
            .adapterType(NetworkAdapterType.BITLABS).build();
    private BitLabsPostbackAdapter adapter;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        ObjectProvider<MeterRegistry> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable(any(Supplier.class))).thenReturn(meterRegistry);
        adapter = new BitLabsPostbackAdapter(provider);
    }

    @Test
    void verifySignature_shouldMatchDocumentedVector_whenUrlAndSecretFromDocs() {
        String url = "https://publisher.com/complete?uid=8cc877ee-af19-488d-b28d-216fb866b996&val=500";
        String secret = "JLOIAUNMHFli7ZJOQVEzm98rzqnm9";

        assertThat(HmacUtils.hmacHex(HmacUtils.HMAC_SHA1, secret, url))
                .isEqualTo("dbcd6bb8ca677344592842a52b4fca9bec36cd4b");
        assertThat(adapter.verifySignature(request(url + "&hash=dbcd6bb8ca677344592842a52b4fca9bec36cd4b"), network,
                secret)).isTrue();
    }

    @Test
    void verifySignature_shouldAcceptUppercaseHex_whenDigestMatches() {
        String query = "uid=" + UID + "&tx=abc&usd=1.00";
        String hash = HmacUtils.hmacHex(HmacUtils.HMAC_SHA1, SECRET, BASE + "?" + query).toUpperCase();
        assertThat(adapter.verifySignature(request(BASE + "?" + query + "&hash=" + hash), network, SECRET)).isTrue();
    }

    @Test
    void verifySignature_shouldReturnFalse_whenParamTampered() {
        String signed = signedUrl("uid=" + UID + "&tx=abc&usd=1.00");
        assertThat(adapter.verifySignature(request(signed.replace("usd=1.00", "usd=9.00")), network, SECRET))
                .isFalse();
    }

    @Test
    void verifySignature_shouldReturnFalse_whenHashMissing() {
        assertThat(adapter.verifySignature(request(BASE + "?uid=" + UID + "&tx=abc&usd=1.00"), network, SECRET))
                .isFalse();
    }

    @Test
    void verifySignature_shouldReturnFalse_whenAnythingFollowsTheDigest() {
        String signed = signedUrl("uid=" + UID + "&tx=abc&usd=1.00");
        assertThat(adapter.verifySignature(request(signed + "&usd=500"), network, SECRET)).isFalse();
        assertThat(adapter.verifySignature(request(signed + "0"), network, SECRET)).isFalse();
    }

    @Test
    void verifySignature_shouldReturnFalse_whenSecretDiffers() {
        assertThat(adapter.verifySignature(request(signedUrl("uid=" + UID + "&tx=abc&usd=1.00")), network,
                "other-secret")).isFalse();
    }

    @Test
    void parse_shouldReturnCredit_whenCompleteWithPositiveUsd() {
        ParsedPostback parsed = parse("uid=" + UID + "&tx=abc123&ref=&type=COMPLETE&usd=1.23456&val=864"
                + "&state=COMPLETED&delay=45&offer_id=777");

        assertThat(parsed.kind()).isEqualTo(PostbackEventKind.CREDIT);
        assertThat(parsed.providerEventKey()).isEqualTo("CREDIT:abc123");
        assertThat(parsed.conversionRef()).isEqualTo("abc123");
        assertThat(parsed.userRef()).isEqualTo(UID);
        assertThat(parsed.clickId()).isNull();
        assertThat(parsed.payoutAmount()).isEqualTo(new BigDecimal("1.2346"));
        assertThat(parsed.payoutCurrency()).isEqualTo("USD");
        assertThat(parsed.networkRewardValue()).isEqualByComparingTo("864");
        assertThat(parsed.recommendedHoldDays()).isEqualTo(45);
        assertThat(parsed.externalOfferId()).isEqualTo("777");
        assertThat(parsed.rawType()).isEqualTo("COMPLETE");
        assertThat(parsed.reason()).isNull();
    }

    @Test
    void parse_shouldTreatUnreplacedMacrosAsAbsent_whenProviderSendsRawMacro() {
        ParsedPostback parsed = parse("uid=" + UID + "&tx=abc&ref=[%REF%]&type=[%ACTIVITY:TYPE%]&usd=0.50"
                + "&state=[%OFFER:TASK:STATE%]&delay=[%OFFER:DELAY:RECOMMENDED%]");

        assertThat(parsed.kind()).isEqualTo(PostbackEventKind.CREDIT);
        assertThat(parsed.rawType()).isNull();
        assertThat(parsed.recommendedHoldDays()).isNull();
    }

    @Test
    void parse_shouldTreatPercentEncodedMacroAsAbsent_whenMacroIsEncoded() {
        ParsedPostback parsed = parse("uid=" + UID + "&tx=abc&ref=%5B%25REF%25%5D&usd=-0.50");
        assertThat(parsed.kind()).isEqualTo(PostbackEventKind.NEEDS_REVIEW);
    }

    @Test
    void parse_shouldReadOnlyTheSignedPart_whenParamsFollowTheHash() {
        String query = "uid=" + UID + "&tx=abc&usd=1.00";
        String url = signedUrl(query);
        // an unsigned trailing parameter would make the signature invalid; parse never looks past the final &hash=
        ParsedPostback parsed = adapter.parse(request(BASE + "?" + query + "&hash=x&usd=999"), network);
        assertThat(parsed.payoutAmount()).isEqualByComparingTo("1.00");
        assertThat(adapter.parse(request(url), network).payoutAmount()).isEqualByComparingTo("1.00");
    }

    @ParameterizedTest
    @ValueSource(strings = { "uid", "tx", "usd", "type", "ref", "state", "val", "delay" })
    void parse_shouldThrowInvalid_whenSecurityParamDuplicated(String name) {
        String query = "uid=" + UID + "&tx=abc&usd=1.00&type=COMPLETE&ref=x&state=COMPLETED&val=1&delay=1&" + name
                + "=" + ("usd".equals(name) ? "2.00" : "dup");
        assertThatThrownBy(() -> parse(query)).isInstanceOf(InvalidPostbackException.class)
                .hasMessage("duplicate parameter " + name);
    }

    @ParameterizedTest
    @ValueSource(strings = { "1e3", "1234567890", "1.123456789", "abc", "+1", "1." })
    void parse_shouldThrowInvalid_whenUsdMalformed(String usd) {
        assertThatThrownBy(() -> parse("uid=" + UID + "&tx=abc&usd=" + usd))
                .isInstanceOf(InvalidPostbackException.class);
    }

    @Test
    void parse_shouldThrowInvalid_whenTxMissingOrTooLong() {
        assertThatThrownBy(() -> parse("uid=" + UID + "&usd=1")).isInstanceOf(InvalidPostbackException.class);
        assertThatThrownBy(() -> parse("uid=" + UID + "&tx=" + "a".repeat(129) + "&usd=1"))
                .isInstanceOf(InvalidPostbackException.class);
    }

    @Test
    void parse_shouldThrowInvalid_whenUsdMissing() {
        assertThatThrownBy(() -> parse("uid=" + UID + "&tx=abc")).isInstanceOf(InvalidPostbackException.class);
    }

    @Test
    void parse_shouldThrowInvalid_whenCreditWithoutUid() {
        assertThatThrownBy(() -> parse("tx=abc&usd=1.00")).isInstanceOf(InvalidPostbackException.class)
                .hasMessage("missing uid");
    }

    @Test
    void parse_shouldIgnore_whenStateNotCompleted() {
        ParsedPostback parsed = parse("uid=" + UID + "&tx=abc&usd=1.00&state=PENDING");
        assertThat(parsed.kind()).isEqualTo(PostbackEventKind.IGNORE);
        assertThat(parsed.conversionRef()).isNull();
        assertThat(meterRegistry.counter(BitLabsPostbackAdapter.NON_COMPLETED_STATE_METRIC).count()).isEqualTo(1);
    }

    @Test
    void parse_shouldIgnoreZeroPayout_whenUsdIsZero() {
        ParsedPostback parsed = parse("uid=" + UID + "&tx=abc&usd=0.00");
        assertThat(parsed.kind()).isEqualTo(PostbackEventKind.IGNORE);
        assertThat(parsed.reason()).isEqualTo("zero payout");
        assertThat(parsed.providerEventKey()).isEqualTo("IGNORE:abc");
    }

    @Test
    void parse_shouldReturnReversal_whenReconciliationNegativeWithRef() {
        ParsedPostback parsed = parse("uid=" + UID + "&tx=rabc&ref=abc&type=RECONCILIATION&usd=-1.00");
        assertThat(parsed.kind()).isEqualTo(PostbackEventKind.REVERSAL);
        assertThat(parsed.conversionRef()).isEqualTo("abc");
        assertThat(parsed.providerEventKey()).isEqualTo("REVERSAL:rabc");
        assertThat(parsed.payoutAmount()).isEqualByComparingTo("-1.00");
        assertThat(parsed.userRef()).isNull();
    }

    @Test
    void parse_shouldReturnReinstatement_whenReconciliationPositiveWithRef() {
        ParsedPostback parsed = parse("tx=rrabc&ref=abc&type=reconciliation&usd=1.00");
        assertThat(parsed.kind()).isEqualTo(PostbackEventKind.REINSTATEMENT);
        assertThat(parsed.conversionRef()).isEqualTo("abc");
    }

    @Test
    void parse_shouldNeedReview_whenReconciliationWithoutRef() {
        assertThat(parse("tx=rabc&type=RECONCILIATION&usd=-1.00").kind()).isEqualTo(PostbackEventKind.NEEDS_REVIEW);
        // ref equal to tx does not count as present
        assertThat(parse("tx=rabc&ref=rabc&type=RECONCILIATION&usd=-1.00").kind())
                .isEqualTo(PostbackEventKind.NEEDS_REVIEW);
    }

    @Test
    void parse_shouldReturnReversal_whenNegativeCompleteWithRef() {
        ParsedPostback parsed = parse("uid=" + UID + "&tx=orabc&ref=abc&type=COMPLETE&usd=-1.00");
        assertThat(parsed.kind()).isEqualTo(PostbackEventKind.REVERSAL);
        assertThat(parsed.conversionRef()).isEqualTo("abc");
    }

    @Test
    void parse_shouldNeedReview_whenNegativeWithoutRef() {
        ParsedPostback parsed = parse("uid=" + UID + "&tx=abc&usd=-1.00");
        assertThat(parsed.kind()).isEqualTo(PostbackEventKind.NEEDS_REVIEW);
        assertThat(parsed.reason()).isEqualTo("negative amount without ref");
    }

    @Test
    void parse_shouldReturnReinstatement_whenBlankTypePrefixedTxWithRefAndPositive() {
        assertThat(parse("tx=rabc&ref=abc&usd=1.00").kind()).isEqualTo(PostbackEventKind.REINSTATEMENT);
        assertThat(parse("tx=orabc&ref=abc&usd=1.00").kind()).isEqualTo(PostbackEventKind.REINSTATEMENT);
    }

    @Test
    void parse_shouldReturnCredit_whenSurveyCreditTypes() {
        assertThat(parse("uid=" + UID + "&tx=a&type=START_BONUS&usd=0.10").kind())
                .isEqualTo(PostbackEventKind.CREDIT);
        assertThat(parse("uid=" + UID + "&tx=a&type=screenout&usd=0.10").kind())
                .isEqualTo(PostbackEventKind.CREDIT);
        // tx without r/or prefix and blank type with a ref is a credit (K9)
        assertThat(parse("uid=" + UID + "&tx=abc&ref=zzz&usd=0.10").kind()).isEqualTo(PostbackEventKind.CREDIT);
    }

    @Test
    void parse_shouldIgnore_whenUnsupportedType() {
        ParsedPostback parsed = parse("uid=" + UID + "&tx=a&type=QUALIFICATION&usd=0.10");
        assertThat(parsed.kind()).isEqualTo(PostbackEventKind.IGNORE);
        assertThat(parsed.reason()).isEqualTo("unsupported type QUALIFICATION");
    }

    @Test
    void parse_shouldIgnoreInvalidDelay_whenOutOfRange() {
        assertThat(parse("uid=" + UID + "&tx=a&usd=1&delay=3651").recommendedHoldDays()).isNull();
        assertThat(parse("uid=" + UID + "&tx=a&usd=1&delay=-1").recommendedHoldDays()).isNull();
        assertThat(parse("uid=" + UID + "&tx=a&usd=1&delay=3650").recommendedHoldDays()).isEqualTo(3650);
    }

    @Test
    void parse_shouldTruncateOfferId_whenLonger() {
        assertThat(parse("uid=" + UID + "&tx=a&usd=1&offer_id=" + "9".repeat(200)).externalOfferId()).hasSize(128);
    }

    @Test
    void supportsMethod_shouldAllowGetOnly() {
        assertThat(adapter.supportsMethod("GET")).isTrue();
        assertThat(adapter.supportsMethod("POST")).isFalse();
    }

    @Test
    void toResponse_shouldUseDefaultTable() {
        assertThat(adapter.toResponse(PostbackOutcome.NEEDS_REVIEW).getStatusCode().value()).isEqualTo(200);
        assertThat(adapter.toResponse(PostbackOutcome.INVALID_REQUEST).getBody()).isEqualTo("INVALID");
        assertThat(adapter.toResponse(PostbackOutcome.REJECTED_IP).getStatusCode().value()).isEqualTo(403);
        assertThat(adapter.toResponse(PostbackOutcome.INTERNAL_ERROR).getBody()).isEqualTo("ERROR");
    }

    private ParsedPostback parse(String query) {
        return adapter.parse(request(signedUrl(query)), network);
    }

    private static String signedUrl(String query) {
        String url = BASE + "?" + query;
        return url + "&hash=" + HmacUtils.hmacHex(HmacUtils.HMAC_SHA1, SECRET, url);
    }

    private static PostbackRequest request(String url) {
        int q = url.indexOf('?');
        return new PostbackRequest("bitlabs", "GET", url, q < 0 ? null : url.substring(q + 1), "18.199.243.90",
                "BitLabs");
    }
}
