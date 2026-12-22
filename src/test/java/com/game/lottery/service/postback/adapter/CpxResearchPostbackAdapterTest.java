package com.game.lottery.service.postback.adapter;

import com.game.lottery.enums.NetworkAdapterType;
import com.game.lottery.enums.PostbackEventKind;
import com.game.lottery.model.AdvertiserNetwork;
import com.game.lottery.service.network.CpxResearchProtocol;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CpxResearchPostbackAdapterTest {

    private static final String SECRET = "test-secret";
    private static final String UID = "4fK9a0b1c2d3e4f5g6h7i8";
    private static final String USER_ID = "lp-" + UID;

    private final AdvertiserNetwork network = AdvertiserNetwork.builder().id(UUID.randomUUID()).code("cpxresearch")
            .adapterType(NetworkAdapterType.CPX_RESEARCH).allowedIps(List.of("188.40.3.73")).build();
    private final CpxResearchPostbackAdapter adapter = new CpxResearchPostbackAdapter();

    @Test
    void verifySignature_shouldAccept_whenHashIsMd5OfTransIdAndSecret() {
        assertThat(verify("status=1&trans_id=991&hash=" + CpxResearchProtocol.hash("991", SECRET))).isTrue();
        assertThat(verify("status=1&trans_id=991&hash=" + CpxResearchProtocol.hash("991", SECRET).toUpperCase()))
                .isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = { "status=1&trans_id=991", "status=1&trans_id=991&hash=", "status=1&trans_id=991&hash=zz",
            "status=1&hash=d41d8cd98f00b204e9800998ecf8427e" })
    void verifySignature_shouldReject_whenHashOrTransIdMissing(String query) {
        assertThat(verify(query)).isFalse();
    }

    @Test
    void verifySignature_shouldReject_whenSecretOrTransIdDiffers() {
        assertThat(verify("trans_id=991&hash=" + CpxResearchProtocol.hash("991", "other"))).isFalse();
        assertThat(verify("trans_id=992&hash=" + CpxResearchProtocol.hash("991", SECRET))).isFalse();
    }

    @Test
    void verifySignature_shouldReject_whenParameterIsRepeated() {
        String hash = CpxResearchProtocol.hash("991", SECRET);
        assertThat(verify("trans_id=991&trans_id=992&hash=" + hash)).isFalse();
        assertThat(verify("trans_id=991&hash=" + hash + "&hash=" + hash)).isFalse();
    }

    /** The user can read this hash in the iframe URL, so it must not authorize a postback. */
    @Test
    void verifySignature_shouldReject_whenIframeHashOfOwnUserIdIsReplayedAsTransId() {
        assertThat(verify("status=1&trans_id=" + USER_ID + "&user_id=" + USER_ID + "&amount_usd=20&hash="
                + CpxResearchProtocol.hash(USER_ID, SECRET))).isFalse();
    }

    @Test
    void verifySignature_shouldReject_whenNetworkHasNoIpAllowlist() {
        network.setAllowedIps(List.of());
        assertThat(verify("trans_id=991&hash=" + CpxResearchProtocol.hash("991", SECRET))).isFalse();
    }

    @Test
    void parse_shouldReturnCredit_whenCompleted() {
        ParsedPostback parsed = parse("status=1&trans_id=991&user_id=" + USER_ID + "&amount_local=862.5"
                + "&amount_usd=1.23456&offer_id=777&type=complete&hash=x");

        assertThat(parsed.kind()).isEqualTo(PostbackEventKind.CREDIT);
        assertThat(parsed.providerEventKey()).isEqualTo("CREDIT:991");
        assertThat(parsed.conversionRef()).isEqualTo("991");
        assertThat(parsed.userRef()).isEqualTo(UID);
        assertThat(parsed.payoutAmount()).isEqualTo(new BigDecimal("1.2346"));
        assertThat(parsed.payoutCurrency()).isEqualTo("USD");
        assertThat(parsed.networkRewardValue()).isEqualByComparingTo("862.5");
        assertThat(parsed.externalOfferId()).isEqualTo("777");
        assertThat(parsed.rawType()).isEqualTo("complete");
        assertThat(parsed.recommendedHoldDays()).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = { "", "&amount_usd=1.00", "&amount_usd=-1.00", "&amount_usd=0" })
    void parse_shouldReverseWholeTransaction_whenCanceled(String amount) {
        ParsedPostback parsed = parse("status=2&trans_id=991&user_id=" + USER_ID + amount + "&hash=x");

        assertThat(parsed.kind()).isEqualTo(PostbackEventKind.REVERSAL);
        assertThat(parsed.providerEventKey()).isEqualTo("REVERSAL:991");
        assertThat(parsed.conversionRef()).isEqualTo("991");
        // null matches any payout in ConversionStateResolver
        assertThat(parsed.payoutAmount()).isNull();
    }

    @Test
    void parse_shouldTreatUnreplacedPlaceholdersAsAbsent_whenCpxDoesNotKnowThem() {
        ParsedPostback parsed = parse("status=1&trans_id=991&user_id=" + USER_ID
                + "&amount_local=%7Bamount_local%7D&amount_usd=0.10&offer_id={offer_ID}&type=%7Btype%7D&hash=x");

        assertThat(parsed.kind()).isEqualTo(PostbackEventKind.CREDIT);
        assertThat(parsed.networkRewardValue()).isNull();
        assertThat(parsed.externalOfferId()).isNull();
        assertThat(parsed.rawType()).isNull();
    }

    @Test
    void parse_shouldLeaveUserUnresolved_whenUserIdWasNotIssuedByUs() {
        assertThat(parse("status=1&trans_id=991&user_id=" + UID + "&amount_usd=1&hash=x").userRef()).isNull();
    }

    @Test
    void parse_shouldNotCredit_whenAmountIsNotPositiveOrStatusUnknown() {
        assertThat(parse("status=1&trans_id=991&user_id=" + USER_ID + "&amount_usd=0&hash=x").kind())
                .isEqualTo(PostbackEventKind.IGNORE);
        assertThat(parse("status=1&trans_id=991&user_id=" + USER_ID + "&amount_usd=-1&hash=x").kind())
                .isEqualTo(PostbackEventKind.NEEDS_REVIEW);
        assertThat(parse("status=3&trans_id=991&user_id=" + USER_ID + "&amount_usd=1&hash=x").kind())
                .isEqualTo(PostbackEventKind.IGNORE);
    }

    @ParameterizedTest
    @ValueSource(strings = { "trans_id=991&user_id=lp-a&amount_usd=1", "status=1&user_id=lp-a&amount_usd=1",
            "status=1&trans_id=991&user_id=lp-a", "status=1&trans_id=991&amount_usd=1",
            "status=1&trans_id=991&user_id=lp-a&amount_usd=1e3", "status=1&status=2&trans_id=991&amount_usd=1" })
    void parse_shouldThrow_whenRequiredParameterMissingInvalidOrRepeated(String query) {
        assertThatThrownBy(() -> parse(query)).isInstanceOf(InvalidPostbackException.class);
    }

    @Test
    void redactedQuery_shouldHideHash_whenLogged() {
        assertThat(adapter.redactedQuery(request("status=1&trans_id=991&hash=abc"), network))
                .isEqualTo("status=1&trans_id=991&hash=***");
    }

    private boolean verify(String query) {
        return adapter.verifySignature(request(query), network, SECRET);
    }

    private ParsedPostback parse(String query) {
        return adapter.parse(request(query), network);
    }

    private static PostbackRequest request(String query) {
        return new PostbackRequest("cpxresearch", "GET",
                "http://localhost/api/public/postback/cpxresearch?" + query, query, "188.40.3.73", null);
    }
}
