package com.game.lottery.service.postback.adapter;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.regex.Pattern;

/** Value rules shared by the adapters (spec 7.3, 7.5). */
final class PostbackValues {

    /** Bounded decimal without exponent. */
    static final Pattern AMOUNT = Pattern.compile("^-?\\d{1,9}(\\.\\d{1,8})?$");
    static final int AMOUNT_SCALE = 4;
    static final int MAX_TXN_LENGTH = 128;
    static final int MAX_OFFER_ID_LENGTH = 128;
    static final int MAX_RAW_TYPE_LENGTH = 32;

    private PostbackValues() {
    }

    /** {@code new BigDecimal(value).setScale(4, HALF_UP)}; invalid format → {@link InvalidPostbackException}. */
    static BigDecimal amount(String name, String value) {
        if (!AMOUNT.matcher(value).matches()) {
            throw new InvalidPostbackException("invalid " + name);
        }
        return new BigDecimal(value).setScale(AMOUNT_SCALE, RoundingMode.HALF_UP);
    }

    /** Required transaction id: non-blank, at most 128 characters. */
    static String txn(String name, String value) {
        if (value == null || value.isBlank()) {
            throw new InvalidPostbackException("missing " + name);
        }
        if (value.length() > MAX_TXN_LENGTH) {
            throw new InvalidPostbackException(name + " longer than " + MAX_TXN_LENGTH);
        }
        return value;
    }

    static String truncate(String value, int max) {
        return value == null || value.length() <= max ? value : value.substring(0, max);
    }
}
