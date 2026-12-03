package com.game.lottery.util;

import java.util.regex.Pattern;

/**
 * ISO-3166 alpha-2 helpers (spec 4.9). Wherever a profile country (user-editable, possibly legacy free text) or an
 * edge-provided country header is used, only values matching {@code ^[A-Z]{2}$} count; anything else is treated as
 * {@code null}.
 */
public final class CountryCodes {

    private static final Pattern ISO_ALPHA2 = Pattern.compile("^[A-Z]{2}$");

    private CountryCodes() {
    }

    public static boolean isIsoAlpha2(String value) {
        return value != null && ISO_ALPHA2.matcher(value).matches();
    }

    /** The value if it is an ISO alpha-2 code, else {@code null}. */
    public static String isoOrNull(String value) {
        return isIsoAlpha2(value) ? value : null;
    }
}
