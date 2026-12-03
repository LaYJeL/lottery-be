package com.game.lottery.util;

import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Phone number normalization and masking (spec 4.8).
 */
public final class PhoneNumbers {

    private static final Pattern SEPARATORS = Pattern.compile("[\\s\\-().]");
    private static final Pattern LOCAL_TRUNK_NUMBER = Pattern.compile("^0\\d{9}$");
    private static final Pattern E164 = Pattern.compile("^\\+[1-9]\\d{7,14}$");
    private static final String MASK = "*****";
    private static final int VISIBLE_PREFIX_DIGITS = 3;
    private static final int VISIBLE_SUFFIX_DIGITS = 2;

    private PhoneNumbers() {
    }

    /**
     * Normalizes {@code raw} to E.164: strips spaces, {@code -}, {@code (}, {@code )}, {@code .}; a leading {@code 00}
     * becomes {@code +}; a national number {@code 0XXXXXXXXX} gets the local trunk country code. The result must match
     * {@code ^\+[1-9]\d{7,14}$}, otherwise the result is empty.
     */
    public static Optional<String> toE164(String raw, String localTrunkCountryCode) {
        if (raw == null) {
            return Optional.empty();
        }
        String compact = SEPARATORS.matcher(raw).replaceAll("");
        if (compact.startsWith("00")) {
            compact = "+" + compact.substring(2);
        } else if (LOCAL_TRUNK_NUMBER.matcher(compact).matches() && localTrunkCountryCode != null) {
            compact = "+" + localTrunkCountryCode + compact.substring(1);
        }
        return E164.matcher(compact).matches() ? Optional.of(compact) : Optional.empty();
    }

    /**
     * Masks a phone number for logs and admin views: keeps {@code +}, the first 3 and the last 2 digits, e.g.
     * {@code +380*****67}. The mask has a fixed length so it does not reveal the number's length.
     */
    public static String mask(String phone) {
        if (phone == null) {
            return null;
        }
        String digits = phone.replaceAll("\\D", "");
        if (digits.length() <= VISIBLE_PREFIX_DIGITS + VISIBLE_SUFFIX_DIGITS) {
            return MASK;
        }
        String prefix = phone.startsWith("+") ? "+" : "";
        return prefix + digits.substring(0, VISIBLE_PREFIX_DIGITS) + MASK
                + digits.substring(digits.length() - VISIBLE_SUFFIX_DIGITS);
    }
}
