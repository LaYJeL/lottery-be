package com.game.lottery.service.postback;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class HmacUtilsTest {

    @Test
    void hmacHex_shouldReturnLowercaseHex_whenSha1AndSha256() {
        assertThat(HmacUtils.hmacHex(HmacUtils.HMAC_SHA1, "JLOIAUNMHFli7ZJOQVEzm98rzqnm9",
                "https://publisher.com/complete?uid=8cc877ee-af19-488d-b28d-216fb866b996&val=500"))
                .isEqualTo("dbcd6bb8ca677344592842a52b4fca9bec36cd4b");
        // RFC 4231 test case 2
        assertThat(HmacUtils.hmacHex(HmacUtils.HMAC_SHA256, "Jefe", "what do ya want for nothing?"))
                .isEqualTo("5bdcc146bf60754e6a042426089575c75a003f089d2739839dec58b964ec3843");
    }

    @Test
    void constantTimeEqualsHex_shouldIgnoreCaseOfProvided_andRejectMismatch() {
        assertThat(HmacUtils.constantTimeEqualsHex("abcdef", "ABCDEF")).isTrue();
        assertThat(HmacUtils.constantTimeEqualsHex("abcdef", "abcdee")).isFalse();
        assertThat(HmacUtils.constantTimeEqualsHex("abcdef", "abcde")).isFalse();
        assertThat(HmacUtils.constantTimeEqualsHex("abcdef", null)).isFalse();
    }
}
