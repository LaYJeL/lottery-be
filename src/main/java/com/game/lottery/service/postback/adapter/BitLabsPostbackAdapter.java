package com.game.lottery.service.postback.adapter;

import com.game.lottery.enums.NetworkAdapterType;
import com.game.lottery.enums.PostbackEventKind;
import com.game.lottery.model.AdvertiserNetwork;
import com.game.lottery.service.postback.HmacUtils;
import com.game.lottery.service.postback.QueryParams;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Metrics;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * BitLabs callbacks (spec 7.3): HMAC-SHA1 over the full URL without the trailing {@code &hash=}, GET only, kind
 * table K1–K10. Amounts are taken from {@code usd} (publisher payout in USD); {@code val} is informational.
 */
@Slf4j
@Component
public class BitLabsPostbackAdapter implements PostbackAdapter {

    static final String HASH_MARKER = "&hash=";
    static final String NON_COMPLETED_STATE_METRIC = "postback.bitlabs.non_completed_state";
    static final String USD = "USD";
    static final int MAX_DELAY_DAYS = 3650;

    static final String P_UID = "uid";
    static final String P_TX = "tx";
    static final String P_REF = "ref";
    static final String P_TYPE = "type";
    static final String P_USD = "usd";
    static final String P_VAL = "val";
    static final String P_STATE = "state";
    static final String P_DELAY = "delay";
    static final String P_OFFER_ID = "offer_id";
    private static final List<String> SECURITY_PARAMS = List.of(P_UID, P_TX, P_REF, P_TYPE, P_USD, P_VAL, P_STATE,
            P_DELAY);

    private static final Pattern SHA1_HEX = Pattern.compile("^[0-9a-fA-F]{40}$");
    private static final Pattern DELAY = Pattern.compile("^\\d{1,4}$");
    private static final String STATE_COMPLETED = "COMPLETED";
    private static final String TYPE_RECONCILIATION = "RECONCILIATION";
    private static final Set<String> CREDIT_TYPES = Set.of("COMPLETE", "START_BONUS", "SCREENOUT");

    private final MeterRegistry meterRegistry;

    public BitLabsPostbackAdapter(ObjectProvider<MeterRegistry> meterRegistry) {
        this.meterRegistry = meterRegistry.getIfAvailable(() -> Metrics.globalRegistry);
    }

    @Override
    public NetworkAdapterType type() {
        return NetworkAdapterType.BITLABS;
    }

    @Override
    public boolean supportsMethod(String httpMethod) {
        return "GET".equalsIgnoreCase(httpMethod);
    }

    @Override
    public boolean verifySignature(PostbackRequest request, AdvertiserNetwork network, String secret) {
        String url = request.verificationUrl();
        int idx = url == null ? -1 : url.lastIndexOf(HASH_MARKER);
        if (idx < 0) {
            return false;
        }
        String provided = url.substring(idx + HASH_MARKER.length());
        if (!SHA1_HEX.matcher(provided).matches()) {
            return false;
        }
        return HmacUtils.constantTimeEqualsHex(HmacUtils.hmacHex(HmacUtils.HMAC_SHA1, secret, url.substring(0, idx)),
                provided);
    }

    /** BitLabs callbacks carry no secret (the hash is a digest of the URL), so nothing is redacted. */
    @Override
    public String redactedQuery(PostbackRequest request, AdvertiserNetwork network) {
        return request.rawQuery();
    }

    @Override
    public ParsedPostback parse(PostbackRequest request, AdvertiserNetwork network) {
        QueryParams params = QueryParams.parse(signedQuery(request.verificationUrl()));
        params.requireAtMostOnce(SECURITY_PARAMS);

        String tx = PostbackValues.txn(P_TX, params.value(P_TX).orElse(null));
        String usdRaw = params.value(P_USD).orElseThrow(() -> new InvalidPostbackException("missing usd"));
        BigDecimal usd = PostbackValues.amount(P_USD, usdRaw);
        String rawType = params.value(P_TYPE).filter(value -> !value.isBlank()).orElse(null);
        String type = rawType == null ? null : rawType.trim().toUpperCase(Locale.ROOT);
        String state = params.value(P_STATE).filter(value -> !value.isBlank())
                .map(value -> value.trim().toUpperCase(Locale.ROOT)).orElse(null);
        String ref = params.value(P_REF).filter(value -> !value.isBlank()).orElse(null);
        boolean refPresent = ref != null && !ref.equals(tx);
        BigDecimal val = params.value(P_VAL).filter(value -> PostbackValues.AMOUNT.matcher(value).matches())
                .map(BigDecimal::new).orElse(null);
        Integer delay = parseDelay(params.value(P_DELAY).orElse(null));
        String offerId = PostbackValues.truncate(params.value(P_OFFER_ID).orElse(null),
                PostbackValues.MAX_OFFER_ID_LENGTH);
        String uid = params.value(P_UID).orElse(null);

        Classification c = classify(tx, usd, type, state, refPresent);
        if (c.kind() == PostbackEventKind.CREDIT && uid == null) {
            throw new InvalidPostbackException("missing uid");
        }
        String conversionRef = switch (c.kind()) {
            case CREDIT -> tx;
            case REVERSAL, REINSTATEMENT -> {
                if (ref.length() > PostbackValues.MAX_TXN_LENGTH) {
                    throw new InvalidPostbackException("ref longer than " + PostbackValues.MAX_TXN_LENGTH);
                }
                yield ref;
            }
            case IGNORE, NEEDS_REVIEW -> null;
        };
        return new ParsedPostback(c.kind(), c.kind().name() + ":" + tx, conversionRef,
                c.kind() == PostbackEventKind.CREDIT ? uid : null, null, usd, USD, val, delay, offerId,
                PostbackValues.truncate(rawType, PostbackValues.MAX_RAW_TYPE_LENGTH), c.reason());
    }

    /** Kind table K1–K10 (first matching row wins). */
    private Classification classify(String tx, BigDecimal usd, String type, String state, boolean refPresent) {
        if (state != null && !STATE_COMPLETED.equals(state)) {
            meterRegistry.counter(NON_COMPLETED_STATE_METRIC).increment();
            log.error("bitlabs non-completed state {} tx={}", state, tx);
            return new Classification(PostbackEventKind.IGNORE, "non-completed state " + state);
        }
        int sign = usd.signum();
        if (sign == 0) {
            return new Classification(PostbackEventKind.IGNORE, "zero payout");
        }
        if (TYPE_RECONCILIATION.equals(type)) {
            if (!refPresent) {
                return new Classification(PostbackEventKind.NEEDS_REVIEW, "reconciliation without ref");
            }
            return new Classification(sign < 0 ? PostbackEventKind.REVERSAL : PostbackEventKind.REINSTATEMENT, null);
        }
        if (sign < 0) {
            if (refPresent) {
                log.warn("negative non-reconciliation callback treated as reversal tx={} type={}", tx, type);
                return new Classification(PostbackEventKind.REVERSAL, null);
            }
            return new Classification(PostbackEventKind.NEEDS_REVIEW, "negative amount without ref");
        }
        if (type == null && refPresent && (tx.startsWith("r") || tx.startsWith("or"))) {
            return new Classification(PostbackEventKind.REINSTATEMENT, null);
        }
        if (type == null || CREDIT_TYPES.contains(type)) {
            return new Classification(PostbackEventKind.CREDIT, null);
        }
        log.warn("unsupported type {} tx={}", type, tx);
        return new Classification(PostbackEventKind.IGNORE, PostbackValues.truncate("unsupported type " + type,
                PostbackValues.MAX_TXN_LENGTH));
    }

    private static Integer parseDelay(String value) {
        if (value == null) {
            return null;
        }
        if (!DELAY.matcher(value).matches() || Integer.parseInt(value) > MAX_DELAY_DAYS) {
            log.warn("Ignoring invalid bitlabs delay value");
            return null;
        }
        return Integer.parseInt(value);
    }

    /** Query part of the signed URL (before the final {@code &hash=}). */
    private static String signedQuery(String verificationUrl) {
        int idx = verificationUrl == null ? -1 : verificationUrl.lastIndexOf(HASH_MARKER);
        if (idx < 0) {
            throw new InvalidPostbackException("missing hash");
        }
        String signed = verificationUrl.substring(0, idx);
        int query = signed.indexOf('?');
        return query < 0 ? "" : signed.substring(query + 1);
    }

    private record Classification(PostbackEventKind kind, String reason) {
    }
}
