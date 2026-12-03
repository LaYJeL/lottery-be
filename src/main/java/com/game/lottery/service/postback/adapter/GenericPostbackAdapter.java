package com.game.lottery.service.postback.adapter;

import com.game.lottery.enums.GenericSignatureMode;
import com.game.lottery.enums.NetworkAdapterType;
import com.game.lottery.enums.PostbackEventKind;
import com.game.lottery.model.AdvertiserNetwork;
import com.game.lottery.model.GenericPostbackConfig;
import com.game.lottery.service.postback.HmacUtils;
import com.game.lottery.service.postback.QueryParams;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Direct affiliate postbacks configured per network via {@link GenericPostbackConfig} (spec 7.5). There is no
 * unsigned mode: {@code HMAC_SHA256} over the URL up to the final signature parameter, or {@code TOKEN} (shared
 * secret in a parameter, constant-time compare, always redacted).
 */
@Slf4j
@Component
public class GenericPostbackAdapter implements PostbackAdapter {

    static final String REDACTED = "***";
    private static final Pattern SHA256_HEX = Pattern.compile("^[0-9a-fA-F]{64}$");
    private static final Pattern CURRENCY = Pattern.compile("^[A-Z]{3}$");

    @Override
    public NetworkAdapterType type() {
        return NetworkAdapterType.GENERIC;
    }

    @Override
    public boolean supportsMethod(String httpMethod) {
        return "GET".equalsIgnoreCase(httpMethod) || "POST".equalsIgnoreCase(httpMethod);
    }

    @Override
    public boolean verifySignature(PostbackRequest request, AdvertiserNetwork network, String secret) {
        GenericPostbackConfig config = network.getPostbackConfig();
        if (config == null || config.signatureMode() == null || config.signatureParam() == null) {
            log.error("GENERIC network without postback config networkId={}", network.getId());
            return false;
        }
        if (config.signatureMode() == GenericSignatureMode.TOKEN) {
            QueryParams params = QueryParams.parse(request.rawQuery());
            List<String> tokens = params.all(config.signatureParam());
            if (tokens.size() != 1 || tokens.get(0).isEmpty()) {
                return false;
            }
            return MessageDigest.isEqual(tokens.get(0).getBytes(StandardCharsets.UTF_8),
                    secret.getBytes(StandardCharsets.UTF_8));
        }
        String url = request.verificationUrl();
        Optional<int[]> marker = hmacMarker(url, config.signatureParam());
        if (marker.isEmpty()) {
            return false;
        }
        String provided = url.substring(marker.get()[1]);
        if (!SHA256_HEX.matcher(provided).matches()) {
            return false;
        }
        return HmacUtils.constantTimeEqualsHex(
                HmacUtils.hmacHex(HmacUtils.HMAC_SHA256, secret, url.substring(0, marker.get()[0])), provided);
    }

    @Override
    public String redactedQuery(PostbackRequest request, AdvertiserNetwork network) {
        String raw = request.rawQuery();
        GenericPostbackConfig config = network.getPostbackConfig();
        if (raw == null || raw.isEmpty() || config == null) {
            return raw;
        }
        Set<String> redact = new HashSet<>();
        if (config.redactParams() != null) {
            redact.addAll(config.redactParams());
        }
        if (config.signatureMode() == GenericSignatureMode.TOKEN && config.signatureParam() != null) {
            redact.add(config.signatureParam());
        }
        if (redact.isEmpty()) {
            return raw;
        }
        List<String> out = new ArrayList<>();
        for (String pair : raw.split("&", -1)) {
            int eq = pair.indexOf('=');
            String rawName = eq < 0 ? pair : pair.substring(0, eq);
            out.add(redact.contains(QueryParams.decode(rawName)) ? rawName + "=" + REDACTED : pair);
        }
        return String.join("&", out);
    }

    @Override
    public ParsedPostback parse(PostbackRequest request, AdvertiserNetwork network) {
        GenericPostbackConfig config = network.getPostbackConfig();
        if (config == null) {
            throw new InvalidPostbackException("network has no postback config");
        }
        QueryParams params = QueryParams.parse(signedQuery(request, config));
        params.requireAtMostOnce(securityParams(config));
        if (config.signatureMode() == GenericSignatureMode.HMAC_SHA256 && params.count(config.signatureParam()) > 0) {
            // the final signature parameter is outside the signed part, so any occurrence inside it is a second one
            throw new InvalidPostbackException("duplicate parameter " + config.signatureParam());
        }

        UUID clickId = params.value(config.clickIdParam()).map(GenericPostbackAdapter::uuidOrNull).orElse(null);
        String txn = PostbackValues.txn(config.txnIdParam(), params.value(config.txnIdParam()).orElse(null));
        BigDecimal payout = config.payoutParam() == null ? null : params.value(config.payoutParam())
                .map(value -> PostbackValues.amount(config.payoutParam(), value)).orElse(null);
        String currency = null;
        if (config.currencyParam() != null) {
            currency = params.value(config.currencyParam()).orElse(null);
            if (currency != null && !CURRENCY.matcher(currency).matches()) {
                throw new InvalidPostbackException("invalid " + config.currencyParam());
            }
        }
        String status = config.statusParam() == null ? null : params.value(config.statusParam()).orElse(null);

        PostbackEventKind kind;
        String reason = null;
        if (config.statusParam() == null || matches(config.approvedValues(), status)) {
            kind = PostbackEventKind.CREDIT;
            if (payout != null && payout.signum() < 0) {
                throw new InvalidPostbackException("negative payout on approval");
            }
            if (payout != null && payout.signum() == 0) {
                kind = PostbackEventKind.IGNORE;
                reason = "zero payout";
            }
        } else if (matches(config.reversedValues(), status)) {
            kind = PostbackEventKind.REVERSAL;
        } else if (matches(config.pendingValues(), status)) {
            kind = PostbackEventKind.IGNORE;
            reason = "network pending";
        } else {
            log.warn("GENERIC postback with unknown status networkId={} txn={}", network.getId(), txn);
            kind = PostbackEventKind.IGNORE;
            reason = "unknown status";
        }
        boolean applies = kind == PostbackEventKind.CREDIT || kind == PostbackEventKind.REVERSAL;
        return new ParsedPostback(kind, kind.name() + ":" + txn, applies ? txn : null, null,
                kind == PostbackEventKind.CREDIT ? clickId : null, payout, currency, null, null, null,
                PostbackValues.truncate(status, PostbackValues.MAX_RAW_TYPE_LENGTH), reason);
    }

    private static String signedQuery(PostbackRequest request, GenericPostbackConfig config) {
        if (config.signatureMode() == GenericSignatureMode.TOKEN) {
            return request.rawQuery();
        }
        String url = request.verificationUrl();
        int[] marker = hmacMarker(url, config.signatureParam())
                .orElseThrow(() -> new InvalidPostbackException("missing " + config.signatureParam()));
        String signed = url.substring(0, marker[0]);
        int query = signed.indexOf('?');
        return query < 0 ? "" : signed.substring(query + 1);
    }

    /** {@code [start of the marker, start of the signature value]}, or empty when the parameter is missing. */
    private static Optional<int[]> hmacMarker(String url, String signatureParam) {
        if (url == null) {
            return Optional.empty();
        }
        String amp = "&" + signatureParam + "=";
        int idx = url.lastIndexOf(amp);
        if (idx >= 0) {
            return Optional.of(new int[] { idx, idx + amp.length() });
        }
        String only = "?" + signatureParam + "=";
        idx = url.lastIndexOf(only);
        return idx < 0 ? Optional.empty() : Optional.of(new int[] { idx, idx + only.length() });
    }

    private static List<String> securityParams(GenericPostbackConfig config) {
        List<String> names = new ArrayList<>();
        names.add(config.clickIdParam());
        names.add(config.txnIdParam());
        names.add(config.payoutParam());
        names.add(config.currencyParam());
        names.add(config.statusParam());
        names.add(config.signatureParam());
        return names;
    }

    private static boolean matches(List<String> values, String status) {
        if (status == null || values == null) {
            return false;
        }
        String normalized = status.toLowerCase(Locale.ROOT);
        return values.stream().anyMatch(value -> value != null && value.toLowerCase(Locale.ROOT).equals(normalized));
    }

    private static UUID uuidOrNull(String value) {
        try {
            UUID uuid = UUID.fromString(value);
            // UUID.fromString accepts short groups ("1-1-1-1-1"); require the canonical form
            return uuid.toString().equalsIgnoreCase(value) ? uuid : null;
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }
}
