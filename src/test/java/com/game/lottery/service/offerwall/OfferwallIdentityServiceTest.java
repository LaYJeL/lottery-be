package com.game.lottery.service.offerwall;

import com.game.lottery.exception.OfferwallIdentityConflictException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Clock;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class OfferwallIdentityServiceTest {

    @Mock
    private JdbcTemplate jdbcTemplate;

    private final UUID userId = UUID.randomUUID();
    private final UUID networkId = UUID.randomUUID();

    @Test
    void newExternalUid_shouldBe22Base62Chars_whenGenerated() {
        OfferwallIdentityService service = new OfferwallIdentityService(jdbcTemplate, Clock.systemUTC());
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < 1000; i++) {
            String uid = service.newExternalUid();
            assertThat(uid).matches("^[A-Za-z0-9]{22}$");
            seen.add(uid);
        }
        assertThat(seen).hasSize(1000);
    }

    @Test
    void base62_shouldLeftPadWithZero_whenValueSmall() {
        assertThat(OfferwallIdentityService.base62(new byte[16])).isEqualTo("0".repeat(22));
        byte[] one = new byte[16];
        one[15] = 61;
        assertThat(OfferwallIdentityService.base62(one)).isEqualTo("0".repeat(21) + "z");
        byte[] max = new byte[16];
        java.util.Arrays.fill(max, (byte) 0xFF);
        assertThat(OfferwallIdentityService.base62(max)).hasSize(22).isEqualTo("7n42DGM5Tflk9n8mt7Fhc7");
    }

    @Test
    void getOrCreate_shouldReuseExistingIdentity_whenPresent() {
        OfferwallIdentityService service = new OfferwallIdentityService(jdbcTemplate, Clock.systemUTC());
        when(jdbcTemplate.queryForList(anyString(), eq(String.class), eq(userId), eq(networkId)))
                .thenReturn(List.of("existingUid0000000000a"));

        assertThat(service.getOrCreate(userId, networkId)).isEqualTo("existingUid0000000000a");
        verify(jdbcTemplate, never()).update(anyString(), any(Object[].class));
    }

    @Test
    void getOrCreate_shouldRetryOnce_whenUidCollides() {
        OfferwallIdentityService service = new OfferwallIdentityService(jdbcTemplate, Clock.systemUTC());
        when(jdbcTemplate.queryForList(anyString(), eq(String.class), eq(userId), eq(networkId)))
                .thenReturn(List.of(), List.of(), List.of("createdUid000000000000"));

        assertThat(service.getOrCreate(userId, networkId)).isEqualTo("createdUid000000000000");
        verify(jdbcTemplate, times(2)).update(anyString(), any(Object[].class));
    }

    @Test
    void getOrCreate_shouldThrowConflict_whenEveryAttemptCollides() {
        OfferwallIdentityService service = new OfferwallIdentityService(jdbcTemplate, Clock.systemUTC());
        when(jdbcTemplate.queryForList(anyString(), eq(String.class), eq(userId), eq(networkId)))
                .thenReturn(List.of());

        assertThatThrownBy(() -> service.getOrCreate(userId, networkId))
                .isInstanceOf(OfferwallIdentityConflictException.class)
                .satisfies(ex -> assertThat(((OfferwallIdentityConflictException) ex).getErrorCode())
                        .isEqualTo("CONCURRENT_UPDATE"));
        verify(jdbcTemplate, times(2)).update(anyString(), any(Object[].class));
    }
}
