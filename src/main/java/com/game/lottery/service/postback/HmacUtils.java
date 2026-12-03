package com.game.lottery.service.postback;

import com.game.lottery.exception.InternalInvariantException;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Locale;

/**
 * HMAC helpers for postback signatures, click IP hashes and the BitLabs iframe hash (spec 7.2). Secrets are never
 * logged.
 */
public final class HmacUtils {

    public static final String HMAC_SHA1 = "HmacSHA1";
    public static final String HMAC_SHA256 = "HmacSHA256";

    private HmacUtils() {
    }

    /** Lowercase hex HMAC of {@code data} (UTF-8) keyed with {@code secret} (UTF-8). */
    public static String hmacHex(String algorithm, String secret, String data) {
        try {
            Mac mac = Mac.getInstance(algorithm);
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), algorithm));
            return HexFormat.of().formatHex(mac.doFinal(data.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException ex) {
            // HmacSHA1 / HmacSHA256 are mandatory JCA algorithms; reaching this is a programming error
            throw new InternalInvariantException("HMAC algorithm unavailable: " + algorithm, ex);
        }
    }

    /**
     * Constant-time comparison of an expected lowercase hex digest with a provided (any-case) hex digest. The caller
     * validates the provided format (length, hex characters) first.
     */
    public static boolean constantTimeEqualsHex(String expected, String provided) {
        if (expected == null || provided == null) {
            return false;
        }
        return MessageDigest.isEqual(expected.getBytes(StandardCharsets.US_ASCII),
                provided.toLowerCase(Locale.ROOT).getBytes(StandardCharsets.US_ASCII));
    }
}
