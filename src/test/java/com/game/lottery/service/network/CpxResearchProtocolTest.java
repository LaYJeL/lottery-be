package com.game.lottery.service.network;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class CpxResearchProtocolTest {

    @Test
    void hash_shouldBeMd5OfValueDashSecret_whenComputed() {
        // printf '%s' 'abc-secret' | md5sum
        assertThat(CpxResearchProtocol.hash("abc", "secret")).isEqualTo("7cda39f6abef5a93916dec707eaf07ef");
    }

    @Test
    void toExternalUid_shouldReturnUidOnlyForOurUserIds_whenRoundTripped() {
        assertThat(CpxResearchProtocol.toExternalUid(CpxResearchProtocol.toUserId("uid1"))).contains("uid1");
        assertThat(CpxResearchProtocol.toExternalUid("uid1")).isEmpty();
        assertThat(CpxResearchProtocol.toExternalUid(null)).isEmpty();
    }
}
