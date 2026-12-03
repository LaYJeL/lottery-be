package com.game.lottery.security.ratelimit;

import com.game.lottery.config.NetworksProperties;
import com.game.lottery.repository.AdvertiserNetworkRepository;
import com.game.lottery.support.MutableClock;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PostbackSourceAllowlistTest {

    private static final int CONCURRENT_REQUESTS = 16;

    private final AdvertiserNetworkRepository repository = mock(AdvertiserNetworkRepository.class);
    private final NetworksProperties networksProperties = new NetworksProperties();
    private final MutableClock clock = new MutableClock();
    private PostbackSourceAllowlist allowlist;

    @BeforeEach
    void setUp() {
        clock.setInstant(Instant.parse("2026-06-01T12:00:00Z"));
        allowlist = new PostbackSourceAllowlist(repository, networksProperties, clock);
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
    void reload_shouldSkipTooBroadEntries_whenPrefixBelowMinimum() {
        when(repository.findAllAllowedIps()).thenReturn(List.of("0.0.0.0/0", "::/0", "10.0.0.0/8", "1.2.3.4"));

        assertThat(allowlist.reload().matchers()).hasSize(1);
        assertThat(allowlist.isAllowlisted("1.2.3.4")).isTrue();
        assertThat(allowlist.isAllowlisted("10.1.2.3")).isFalse();
        assertThat(allowlist.isAllowlisted("8.8.8.8")).isFalse();
        assertThat(allowlist.isAllowlisted("2001:db8::1")).isFalse();
    }

    @Test
    void isAllowlisted_shouldNotQueryDatabase_whenSnapshotYoungerThanFallbackAge() {
        when(repository.findAllAllowedIps()).thenReturn(List.of("1.2.3.4"), List.of("5.6.7.8"));
        allowlist.refresh();

        clock.advance(PostbackSourceAllowlist.REFRESH_INTERVAL.plusSeconds(1));
        assertThat(allowlist.isAllowlisted("5.6.7.8")).isFalse();
        assertThat(allowlist.isAllowlisted("1.2.3.4")).isTrue();
        verify(repository, times(1)).findAllAllowedIps();

        allowlist.refresh(); // background refresh picks up the change
        assertThat(allowlist.isAllowlisted("5.6.7.8")).isTrue();
        verify(repository, times(2)).findAllAllowedIps();
    }

    @Test
    void isAllowlisted_shouldReloadOnce_whenBackgroundRefreshStalled() {
        when(repository.findAllAllowedIps()).thenReturn(List.of("1.2.3.4"), List.of("5.6.7.8"));

        assertThat(allowlist.isAllowlisted("1.2.3.4")).isTrue(); // first request loads the never-loaded snapshot
        clock.advance(PostbackSourceAllowlist.STALE_FALLBACK_AGE.plusSeconds(1));
        assertThat(allowlist.isAllowlisted("5.6.7.8")).isTrue();
        assertThat(allowlist.isAllowlisted("5.6.7.8")).isTrue();
        verify(repository, times(2)).findAllAllowedIps();
    }

    @Test
    void isAllowlisted_shouldRunOneQueryWithoutQueueing_whenManyRequestsSeeStaleSnapshot() throws Exception {
        CountDownLatch reloadStarted = new CountDownLatch(1);
        CountDownLatch releaseReload = new CountDownLatch(1);
        when(repository.findAllAllowedIps()).thenAnswer(invocation -> {
            reloadStarted.countDown();
            assertThat(releaseReload.await(5, TimeUnit.SECONDS)).isTrue();
            return List.of("1.2.3.4");
        });

        ExecutorService executor = Executors.newFixedThreadPool(CONCURRENT_REQUESTS);
        try {
            Future<Boolean> loader = executor.submit(() -> allowlist.isAllowlisted("1.2.3.4"));
            assertThat(reloadStarted.await(5, TimeUnit.SECONDS)).isTrue();

            // While the first request holds the reload, the others answer from the current snapshot at once
            List<Future<Boolean>> others = new ArrayList<>();
            for (int i = 0; i < CONCURRENT_REQUESTS - 1; i++) {
                others.add(executor.submit(() -> allowlist.isAllowlisted("1.2.3.4")));
            }
            for (Future<Boolean> other : others) {
                assertThat(other.get(2, TimeUnit.SECONDS)).isFalse();
            }

            releaseReload.countDown();
            assertThat(loader.get(5, TimeUnit.SECONDS)).isTrue();
        } finally {
            releaseReload.countDown();
            executor.shutdownNow();
        }
        verify(repository, times(1)).findAllAllowedIps();
        assertThat(allowlist.isAllowlisted("1.2.3.4")).isTrue();
        verify(repository, times(1)).findAllAllowedIps();
    }

    @Test
    void isAllowlisted_shouldNotTouchDatabase_whenRemoteIpBlank() {
        assertThat(allowlist.isAllowlisted(" ")).isFalse();
        verify(repository, never()).findAllAllowedIps();
    }

    @Test
    void reload_shouldKeepPreviousSnapshot_whenDatabaseFails() {
        when(repository.findAllAllowedIps()).thenReturn(List.of("1.2.3.4")).thenThrow(new IllegalStateException("db"));

        allowlist.reload();
        allowlist.reload();

        assertThat(allowlist.isAllowlisted("1.2.3.4")).isTrue();
    }

    @Test
    void reload_shouldNotRetryOnEveryRequest_whenDatabaseFailsOnFirstLoad() {
        when(repository.findAllAllowedIps()).thenThrow(new IllegalStateException("db"));

        assertThat(allowlist.isAllowlisted("1.2.3.4")).isFalse();
        assertThat(allowlist.isAllowlisted("1.2.3.4")).isFalse();
        clock.advance(Duration.ofSeconds(30));
        assertThat(allowlist.isAllowlisted("1.2.3.4")).isFalse();
        verify(repository, times(1)).findAllAllowedIps();
    }
}
