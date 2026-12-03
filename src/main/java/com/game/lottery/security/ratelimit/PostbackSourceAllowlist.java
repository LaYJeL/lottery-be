package com.game.lottery.security.ratelimit;

import com.game.lottery.config.NetworksProperties;
import com.game.lottery.repository.AdvertiserNetworkRepository;
import com.game.lottery.service.postback.IpAllowlist;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.web.util.matcher.IpAddressMatcher;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Union of every network's {@code allowed_ips} (spec 10.3). Requests from these sources bypass the {@code postback}
 * bucket, so a provider's retry burst after an outage is never throttled.
 * <p>
 * The snapshot is refreshed in the background every {@link #REFRESH_INTERVAL} (per instance, so no ShedLock) and
 * eagerly via {@link #reload()} after a network is saved; the request path only reads it. As a fallback (first
 * request before the first refresh, or a stalled scheduler) a request that sees a snapshot older than
 * {@link #STALE_FALLBACK_AGE} triggers <b>one</b> non-blocking reload: concurrent requests never queue behind it and
 * keep using the current snapshot, so a burst of postbacks cannot turn into a burst of database queries.
 * <p>
 * Entries broader than {@code app.networks.min-allowed-ipv4-prefix} / {@code min-allowed-ipv6-prefix} are skipped,
 * so a too-wide entry can never switch off postback rate limiting for everyone.
 */
@Slf4j
@Component
public class PostbackSourceAllowlist {

    static final Duration REFRESH_INTERVAL = Duration.ofSeconds(60);
    /** Age after which the request path reloads itself (the background refresh missed at least one round). */
    static final Duration STALE_FALLBACK_AGE = REFRESH_INTERVAL.multipliedBy(2);

    private final AdvertiserNetworkRepository networkRepository;
    private final NetworksProperties networksProperties;
    private final Clock clock;
    private final ReentrantLock reloadLock = new ReentrantLock();

    private volatile Snapshot snapshot = new Snapshot(List.of(), Instant.MIN);

    public PostbackSourceAllowlist(AdvertiserNetworkRepository networkRepository,
            NetworksProperties networksProperties, Clock clock) {
        this.networkRepository = networkRepository;
        this.networksProperties = networksProperties;
        this.clock = clock;
    }

    /** {@code true} when {@code remoteIp} is on any network's allowlist. Never waits for a reload. */
    public boolean isAllowlisted(String remoteIp) {
        if (remoteIp == null || remoteIp.isBlank()) {
            return false;
        }
        Snapshot current = snapshot;
        if (isOlderThan(current, STALE_FALLBACK_AGE)) {
            current = reloadIfStillStale(current);
        }
        for (IpAddressMatcher matcher : current.matchers()) {
            if (IpAllowlist.matches(matcher, remoteIp)) {
                return true;
            }
        }
        return false;
    }

    /** Background refresh (spec 10.3 "reloaded every 60 s"); runs on every instance. */
    @Scheduled(fixedDelay = 60, initialDelay = 0, timeUnit = TimeUnit.SECONDS)
    public void refresh() {
        reload();
    }

    /** Reloads the allowlist from the database (called after any network save and by {@link #refresh()}). */
    public Snapshot reload() {
        reloadLock.lock();
        try {
            return load();
        } finally {
            reloadLock.unlock();
        }
    }

    /**
     * Request-path fallback: reloads only if no other thread is reloading right now and nobody refreshed the snapshot
     * since {@code observed} was read; otherwise returns the current snapshot immediately.
     */
    private Snapshot reloadIfStillStale(Snapshot observed) {
        if (!reloadLock.tryLock()) {
            return snapshot;
        }
        try {
            Snapshot current = snapshot;
            if (current != observed && !isOlderThan(current, STALE_FALLBACK_AGE)) {
                return current;
            }
            return load();
        } finally {
            reloadLock.unlock();
        }
    }

    /** Caller holds {@link #reloadLock}. */
    private Snapshot load() {
        List<IpAddressMatcher> matchers = new ArrayList<>();
        try {
            for (String entry : networkRepository.findAllAllowedIps()) {
                toMatcher(entry).ifPresent(matchers::add);
            }
        } catch (RuntimeException ex) {
            // Keep the previous snapshot: failing to bypass only means allowlisted sources are rate limited too
            log.error("Could not reload postback source allowlist, keeping previous snapshot: {}", ex.toString());
            snapshot = new Snapshot(snapshot.matchers(), Instant.now(clock));
            return snapshot;
        }
        snapshot = new Snapshot(List.copyOf(matchers), Instant.now(clock));
        return snapshot;
    }

    private Optional<IpAddressMatcher> toMatcher(String entry) {
        Optional<IpAddressMatcher> matcher = IpAllowlist.parseEntry(entry);
        if (matcher.isEmpty()) {
            log.warn("Ignoring non-literal or invalid postback allowlist entry");
            return Optional.empty();
        }
        if (IpAllowlist.isBroaderThan(entry, networksProperties.getMinAllowedIpv4Prefix(),
                networksProperties.getMinAllowedIpv6Prefix())) {
            log.warn("Ignoring too broad postback allowlist entry for the rate-limit bypass: {}", entry.trim());
            return Optional.empty();
        }
        return matcher;
    }

    private boolean isOlderThan(Snapshot candidate, Duration age) {
        return candidate.loadedAt().plus(age).isBefore(Instant.now(clock));
    }

    /** Immutable view of the loaded matchers. */
    public record Snapshot(List<IpAddressMatcher> matchers, Instant loadedAt) {
    }
}
