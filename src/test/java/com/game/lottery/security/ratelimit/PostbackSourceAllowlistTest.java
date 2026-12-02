package com.game.lottery.security.ratelimit;

import com.game.lottery.repository.AdvertiserNetworkRepository;
import com.game.lottery.support.MutableClock;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PostbackSourceAllowlistTest {

    private final AdvertiserNetworkRepository repository = mock(AdvertiserNetworkRepository.class);
    private final MutableClock clock = new MutableClock();
    private PostbackSourceAllowlist allowlist;

    @BeforeEach
    void setUp() {
        clock.setInstant(Instant.parse("2026-06-01T12:00:00Z"));
        allowlist = new PostbackSourceAllowlist(repository, clock);
    }

    @Test
    void isAllowlisted_shouldMatchLiteralIpsAndCidrs_whenConfigured() {
        when(repository.findAllAllowedIps()).thenReturn(List.of("18.199.243.90", "10.20.0.0/16", "2001:db8::/32"));

        assertThat(allowlist.isAllowlisted("18.199.243.90")).isTrue();
        assertThat(allowlist.isAllowlisted("10.20.5.6")).isTrue();
        assertThat(allowlist.isAllowlisted("2001:db8::1")).isTrue();
        assertThat(allowlist.isAllowlisted("18.199.243.91")).isFalse();
        assertThat(allowlist.isAllowlisted(null)).isFalse();
        assertThat(allowlist.isAllowlisted("not-an-ip")).isFalse();
    }

    @Test
    void isAllowlisted_shouldIgnoreHostnamesAndGarbage_whenLoading() {
        when(repository.findAllAllowedIps()).thenReturn(List.of("example.com", "999.1.1.1", "1.2.3.4/99", "", "1.2.3.4"));

        assertThat(allowlist.reload().matchers()).hasSize(1);
        assertThat(allowlist.isAllowlisted("1.2.3.4")).isTrue();
    }

    @Test
    void isAllowlisted_shouldReloadLazily_whenSnapshotOlderThanRefreshInterval() {
        when(repository.findAllAllowedIps()).thenReturn(List.of("1.2.3.4"), List.of("5.6.7.8"));

        assertThat(allowlist.isAllowlisted("1.2.3.4")).isTrue();
        clock.advance(Duration.ofSeconds(30));
        assertThat(allowlist.isAllowlisted("5.6.7.8")).isFalse();
        clock.advance(PostbackSourceAllowlist.REFRESH_INTERVAL);
        assertThat(allowlist.isAllowlisted("5.6.7.8")).isTrue();
        verify(repository, times(2)).findAllAllowedIps();
    }

    @Test
    void reload_shouldKeepPreviousSnapshot_whenDatabaseFails() {
        when(repository.findAllAllowedIps()).thenReturn(List.of("1.2.3.4")).thenThrow(new IllegalStateException("db"));

        allowlist.reload();
        allowlist.reload();

        assertThat(allowlist.isAllowlisted("1.2.3.4")).isTrue();
    }
}
