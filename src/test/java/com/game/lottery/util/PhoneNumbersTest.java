package com.game.lottery.util;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

class PhoneNumbersTest {

    private static final String UA = "380";

    @ParameterizedTest
    @CsvSource({
            "+380501234567, +380501234567",
            "'+380 50 123 45 67', +380501234567",
            "'+38 (050) 123-45-67', +380501234567",
            "00380501234567, +380501234567",
            "0501234567, +380501234567",
            "'050.123.45.67', +380501234567",
            "+14155550123, +14155550123"
    })
    void toE164_shouldNormalize_whenNumberIsValid(String raw, String expected) {
        assertThat(PhoneNumbers.toE164(raw, UA)).contains(expected);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"   ", "abc", "+0501234567", "+1234567", "+1234567890123456", "501234567", "+38050abc4567"})
    void toE164_shouldReject_whenNumberIsInvalid(String raw) {
        assertThat(PhoneNumbers.toE164(raw, UA)).isEmpty();
    }

    @Test
    void toE164_shouldNotApplyTrunkCode_whenNoTrunkCodeConfigured() {
        assertThat(PhoneNumbers.toE164("0501234567", null)).isEmpty();
    }

    @Test
    void mask_shouldKeepPrefixAndLastTwoDigits_whenNumberIsLong() {
        assertThat(PhoneNumbers.mask("+380501234567")).isEqualTo("+380*****67");
        assertThat(PhoneNumbers.mask("+14155550123")).isEqualTo("+141*****23");
    }

    @Test
    void mask_shouldHideEverything_whenNumberIsShort() {
        assertThat(PhoneNumbers.mask("12345")).isEqualTo("*****");
        assertThat(PhoneNumbers.mask(null)).isNull();
    }
}
