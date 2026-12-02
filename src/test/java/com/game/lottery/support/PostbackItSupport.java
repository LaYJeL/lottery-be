package com.game.lottery.support;

import com.game.lottery.dto.points.PointsBalanceDto;
import com.game.lottery.enums.ConversionStatus;
import com.game.lottery.enums.RedemptionStatus;
import com.game.lottery.model.AdvertiserNetwork;
import com.game.lottery.model.Conversion;
import com.game.lottery.model.RedemptionOption;
import com.game.lottery.model.RedemptionRequest;
import com.game.lottery.repository.AdvertiserNetworkRepository;
import com.game.lottery.repository.ConversionRepository;
import com.game.lottery.repository.RedemptionOptionRepository;
import com.game.lottery.repository.RedemptionRequestRepository;
import com.game.lottery.service.UserProvisioningService;
import com.game.lottery.service.conversion.ConversionHistoryRecorder;
import com.game.lottery.service.ledger.ConversionLedgerOps;
import com.game.lottery.service.ledger.PointsQueryService;
import com.game.lottery.service.ledger.RedemptionLedgerOps;
import com.game.lottery.service.offerwall.OfferwallIdentityService;
import com.game.lottery.service.postback.HmacUtils;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/**
 * Shared helpers of the postback integration tests (spec 12.3): BitLabs users and signed callbacks, conversion and
 * ledger lookups, and a stand-in for the hold-release job.
 */
public abstract class PostbackItSupport extends IntegrationTestBase {

    /** On the BitLabs allowlist seeded by migration 027. */
    protected static final String BITLABS_IP = "18.199.243.90";
    protected static final String BITLABS_SECRET = "test-secret";
    protected static final String BITLABS_PATH = "/api/public/postback/bitlabs";
    protected static final String PUBLIC_BASE = "http://localhost";

    @Autowired
    protected UserProvisioningService userProvisioningService;
    @Autowired
    protected OfferwallIdentityService identityService;
    @Autowired
    protected AdvertiserNetworkRepository networkRepository;
    @Autowired
    protected ConversionRepository conversionRepository;
    @Autowired
    protected PointsQueryService pointsQueryService;
    @Autowired
    protected ConversionLedgerOps conversionLedgerOps;
    @Autowired
    protected ConversionHistoryRecorder historyRecorder;
    @Autowired
    protected RedemptionOptionRepository optionRepository;
    @Autowired
    protected RedemptionRequestRepository redemptionRepository;
    @Autowired
    protected RedemptionLedgerOps redemptionLedgerOps;
    @Autowired
    protected JdbcTemplate jdbcTemplate;
    @Autowired
    private PlatformTransactionManager transactionManager;

    protected TransactionTemplate tx;
    protected AdvertiserNetwork bitlabs;

    @BeforeEach
    void setUpPostbackSupport() {
        tx = new TransactionTemplate(transactionManager);
        bitlabs = networkRepository.findByCode("bitlabs").orElseThrow();
    }

    /** A provisioned user with points accounts created lazily by the first credit. */
    protected UUID newUser() {
        UUID id = UUID.randomUUID();
        return userProvisioningService.ensureUserExists(Jwt.withTokenValue("token").header("alg", "none")
                .subject(id.toString()).claim("email", id + "@postback-it.test").build());
    }

    /** External BitLabs uid of {@code userId} (created on first use, as the offerwall URL endpoint does). */
    protected String bitlabsUid(UUID userId) {
        return identityService.getOrCreate(userId, bitlabs.getId());
    }

    protected static String uniqueTx() {
        return "it" + UUID.randomUUID().toString().replace("-", "").substring(0, 20);
    }

    /** {@code query&hash=<hex HMAC-SHA1 of http://localhost/api/public/postback/bitlabs?query>}, as BitLabs signs. */
    protected static String signedBitlabsQuery(String query) {
        String url = PUBLIC_BASE + BITLABS_PATH + "?" + query;
        return query + "&hash=" + HmacUtils.hmacHex(HmacUtils.HMAC_SHA1, BITLABS_SECRET, url);
    }

    /** Signed BitLabs callback from the allowlisted source IP. */
    protected ResultActions bitlabsCallback(String query) throws Exception {
        return bitlabsCallbackFrom(BITLABS_IP, signedBitlabsQuery(query));
    }

    protected ResultActions bitlabsCallbackFrom(String remoteIp, String rawQuery) throws Exception {
        return mockMvc.perform(get(URI.create(BITLABS_PATH + "?" + rawQuery)).with(request -> {
            request.setRemoteAddr(remoteIp);
            return request;
        }));
    }

    protected static String credit(String uid, String tx, String usd) {
        return "uid=" + uid + "&tx=" + tx + "&type=COMPLETE&usd=" + usd + "&state=COMPLETED";
    }

    protected static String reconciliation(String tx, String ref, String usd) {
        return "uid=&tx=" + tx + "&ref=" + ref + "&type=RECONCILIATION&usd=" + usd;
    }

    protected Conversion conversion(UUID networkId, String ref) {
        return conversionRepository.findByNetworkIdAndExternalTxnId(networkId, ref).orElseThrow();
    }

    protected Conversion bitlabsConversion(String ref) {
        return conversion(bitlabs.getId(), ref);
    }

    protected long conversionCount(UUID networkId, String ref) {
        return jdbcTemplate.queryForObject("SELECT count(*) FROM lottery.conversions WHERE network_id = ?"
                + " AND external_txn_id = ?", Long.class, networkId, ref);
    }

    protected long ledgerTransactions(UUID conversionId, String type) {
        return jdbcTemplate.queryForObject("SELECT count(*) FROM lottery.points_transactions"
                + " WHERE reference_type = 'CONVERSION' AND reference_id = ? AND type = ?", Long.class, conversionId,
                type);
    }

    protected long ledgerTransactions(UUID conversionId) {
        return jdbcTemplate.queryForObject("SELECT count(*) FROM lottery.points_transactions"
                + " WHERE reference_type = 'CONVERSION' AND reference_id = ?", Long.class, conversionId);
    }

    protected PointsBalanceDto balance(UUID userId) {
        return pointsQueryService.getBalance(userId);
    }

    /** Raw-log rows whose stored query contains {@code fragment}, newest first. */
    protected List<Map<String, Object>> postbackRows(String fragment) {
        return jdbcTemplate.queryForList("SELECT processing_status, sampled, signature_valid, ip_allowed, raw_query,"
                + " event_kind, provider_event_key, conversion_ref, conversion_id, error_message"
                + " FROM lottery.postback_events WHERE raw_query LIKE ? ORDER BY received_at DESC, id DESC",
                "%" + fragment + "%");
    }

    protected Map<String, Object> singlePostbackRow(String fragment) {
        List<Map<String, Object>> rows = postbackRows(fragment);
        assertThat(rows).as("postback rows containing %s", fragment).hasSize(1);
        return rows.get(0);
    }

    protected void setBitlabsMode(String mode) {
        jdbcTemplate.update("UPDATE lottery.advertiser_networks SET postback_mode = ? WHERE code = 'bitlabs'", mode);
    }

    /**
     * Releases a due conversion the way the hold-release job does (spec 7.8, per item): lock, re-check, L2,
     * {@code APPROVED}, history. TODO(BE-2b): replace with {@code ConversionHoldReleaseService.releaseDue(now)}.
     */
    protected void releaseLikeJob(UUID conversionId) {
        tx.executeWithoutResult(status -> {
            Conversion conversion = conversionRepository.findByIdForUpdate(conversionId).orElseThrow();
            assertThat(conversion.getStatus()).isEqualTo(ConversionStatus.PENDING);
            assertThat(conversion.isReviewRequired()).isFalse();
            assertThat(conversion.getHoldUntil()).isBeforeOrEqualTo(clock.instant());
            UUID txnId = conversionLedgerOps.postRelease(conversion, "Hold released", null).orElse(null);
            conversion.setStatus(ConversionStatus.APPROVED);
            conversion.setApprovedAt(clock.instant());
            historyRecorder.record(conversion, new ConversionHistoryRecorder.Change(ConversionStatus.PENDING,
                    "hold released", null, txnId, null), clock.instant());
        });
    }

    /** Reserves {@code points} for a pending redemption (L6), lowering AVAILABLE. Returns the redemption id. */
    protected UUID reserveRedemption(UUID userId, long points) {
        return tx.execute(status -> {
            RedemptionOption option = optionRepository.save(RedemptionOption.builder()
                    .code("PB_IT_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12).toUpperCase())
                    .title("Postback IT voucher")
                    .pointsCost(points)
                    .faceValue(new BigDecimal("0.25"))
                    .faceCurrency("USD")
                    .build());
            RedemptionRequest redemption = redemptionRepository.save(RedemptionRequest.builder()
                    .userId(userId)
                    .option(option)
                    .pointsCost(points)
                    .faceValue(option.getFaceValue())
                    .faceCurrency(option.getFaceCurrency())
                    .status(RedemptionStatus.PENDING)
                    .build());
            redemption.setReserveTxnId(redemptionLedgerOps.reserve(redemption, "Redemption requested"));
            return redemption.getId();
        });
    }
}
