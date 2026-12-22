package com.game.lottery.service.postback.adapter;

import com.game.lottery.enums.NetworkAdapterType;
import com.game.lottery.enums.PostbackEventKind;
import com.game.lottery.model.AdvertiserNetwork;
import com.game.lottery.service.network.CpxResearchProtocol;
import com.game.lottery.service.postback.HmacUtils;
import com.game.lottery.service.postback.QueryParams;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * CPX Research postbacks: GET with {@code hash = md5(trans_id-<app secure hash>)}. {@code status=1} is a completed
 * survey, {@code status=2} cancels the transaction with the same {@code trans_id}.
 * <p>
 * The hash covers {@code trans_id} only, not the user, the amount or the status. The source IP allowlist is therefore
 * part of the authentication: a network without one rejects every postback.
 */
@Slf4j
@Component
public class CpxResearchPostbackAdapter implements PostbackAdapter {

    static final String P_STATUS = "status";
    static final String P_TRANS_ID = "trans_id";
    static final String P_USER_ID = "user_id";
    static final String P_AMOUNT_LOCAL = "amount_local";
    static final String P_AMOUNT_USD = "amount_usd";
    static final String P_OFFER_ID = "offer_id";
    static final String P_TYPE = "type";
    static final String P_HASH = "hash";
    /** Query to append to the network's postback URL in the CPX publisher portal; CPX fills in the placeholders. */
    public static final String QUERY_TEMPLATE = P_STATUS + "={status}&" + P_TRANS_ID + "={trans_id}&" + P_USER_ID
            + "={user_id}&" + P_AMOUNT_LOCAL + "={amount_local}&" + P_AMOUNT_USD + "={amount_usd}&" + P_OFFER_ID
            + "={offer_ID}&" + P_TYPE + "={type}&" + P_HASH + "={secure_hash}";

    private static final List<String> SECURITY_PARAMS = List.of(P_STATUS, P_TRANS_ID, P_USER_ID, P_AMOUNT_LOCAL,
            P_AMOUNT_USD, P_OFFER_ID, P_TYPE, P_HASH);
    private static final Pattern MD5_HEX = Pattern.compile("^[0-9a-fA-F]{32}$");
    /** Placeholder that CPX did not replace, e.g. {@code {type}}. */
    private static final Pattern MACRO = Pattern.compile("^\\{.*}$");
    private static final String STATUS_COMPLETED = "1";
    private static final String STATUS_CANCELED = "2";
    private static final String USD = "USD";

    @Override
    public NetworkAdapterType type() {
        return NetworkAdapterType.CPX_RESEARCH;
    }

    @Override
    public boolean supportsMethod(String httpMethod) {
        return "GET".equalsIgnoreCase(httpMethod);
    }

    @Override
    public boolean verifySignature(PostbackRequest request, AdvertiserNetwork network, String secret) {
        if (network.getAllowedIps().isEmpty()) {
            log.error("CPX Research network without an IP allowlist, postbacks are rejected networkId={}",
                    network.getId());
            return false;
        }
        QueryParams params = QueryParams.parse(request.rawQuery());
        List<String> transIds = params.all(P_TRANS_ID);
        List<String> hashes = params.all(P_HASH);
        if (transIds.size() != 1 || hashes.size() != 1 || !MD5_HEX.matcher(hashes.get(0)).matches()) {
            return false;
        }
        String transId = transIds.get(0);
        if (transId.isEmpty() || CpxResearchProtocol.isUserId(transId)) {
            return false;
        }
        return HmacUtils.constantTimeEqualsHex(CpxResearchProtocol.hash(transId, secret), hashes.get(0));
    }

    /** The hash alone authorizes any amount and status for its {@code trans_id}, so it is not stored. */
    @Override
    public String redactedQuery(PostbackRequest request, AdvertiserNetwork network) {
        return QueryParams.redact(request.rawQuery(), Set.of(P_HASH));
    }

    @Override
    public ParsedPostback parse(PostbackRequest request, AdvertiserNetwork network) {
        QueryParams params = QueryParams.parse(request.rawQuery());
        params.requireAtMostOnce(SECURITY_PARAMS);

        String transId = PostbackValues.txn(P_TRANS_ID, value(params, P_TRANS_ID).orElse(null));
        String status = value(params, P_STATUS).orElseThrow(() -> new InvalidPostbackException("missing status"));
        String offerId = PostbackValues.truncate(value(params, P_OFFER_ID).orElse(null),
                PostbackValues.MAX_OFFER_ID_LENGTH);
        String type = PostbackValues.truncate(value(params, P_TYPE).orElse(null), PostbackValues.MAX_RAW_TYPE_LENGTH);

        return switch (status) {
            case STATUS_COMPLETED -> completed(params, transId, offerId, type);
            // A cancellation always takes back the whole transaction, so its amount (if any) is not compared
            case STATUS_CANCELED -> new ParsedPostback(PostbackEventKind.REVERSAL, key(PostbackEventKind.REVERSAL,
                    transId), transId, null, null, null, USD, null, null, offerId, type, null);
            default -> {
                log.error("CPX Research postback with unsupported status trans_id={}", transId);
                yield notApplied(PostbackEventKind.IGNORE, transId, null, offerId, type, "unsupported status "
                        + PostbackValues.truncate(status, PostbackValues.MAX_RAW_TYPE_LENGTH));
            }
        };
    }

    private static ParsedPostback completed(QueryParams params, String transId, String offerId, String type) {
        BigDecimal usd = PostbackValues.amount(P_AMOUNT_USD, value(params, P_AMOUNT_USD)
                .orElseThrow(() -> new InvalidPostbackException("missing " + P_AMOUNT_USD)));
        if (usd.signum() == 0) {
            return notApplied(PostbackEventKind.IGNORE, transId, usd, offerId, type, "zero payout");
        }
        if (usd.signum() < 0) {
            return notApplied(PostbackEventKind.NEEDS_REVIEW, transId, usd, offerId, type,
                    "negative amount on completion");
        }
        String userId = value(params, P_USER_ID).orElseThrow(() -> new InvalidPostbackException("missing user_id"));
        BigDecimal local = value(params, P_AMOUNT_LOCAL)
                .filter(amount -> PostbackValues.AMOUNT.matcher(amount).matches()).map(BigDecimal::new).orElse(null);
        return new ParsedPostback(PostbackEventKind.CREDIT, key(PostbackEventKind.CREDIT, transId), transId,
                CpxResearchProtocol.toExternalUid(userId).orElse(null), null, usd, USD, local, null, offerId, type,
                null);
    }

    private static ParsedPostback notApplied(PostbackEventKind kind, String transId, BigDecimal usd, String offerId,
            String type, String reason) {
        return new ParsedPostback(kind, key(kind, transId), null, null, null, usd, USD, null, null, offerId, type,
                reason);
    }

    private static String key(PostbackEventKind kind, String transId) {
        return kind.name() + ":" + transId;
    }

    private static Optional<String> value(QueryParams params, String name) {
        return params.value(name).filter(value -> !value.isBlank() && !MACRO.matcher(value).matches());
    }
}
