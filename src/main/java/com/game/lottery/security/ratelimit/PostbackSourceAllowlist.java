package com.game.lottery.security.ratelimit;

import com.game.lottery.repository.AdvertiserNetworkRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.web.util.matcher.IpAddressMatcher;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Union of every network's {@code allowed_ips} (spec 10.3). Requests from these sources bypass the {@code postback}
 * bucket, so a provider's retry burst after an outage is never throttled. The snapshot is refreshed lazily when it is
 * older than {@link #REFRESH_INTERVAL} (per instance, no scheduled job) and eagerly via {@link #reload()} after a
 * network is saved.
 */
@Slf4j
@Component
public class PostbackSourceAllowlist {

    static final Duration REFRESH_INTERVAL = Duration.ofSeconds(60);

    /** Literal IPv4/IPv6 address with optional prefix length; checked before IpAddressMatcher (no DNS lookups). */
    private static final String IPV4_OCTET = "(?:25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)";
    private static final Pattern LITERAL_IP_OR_CIDR = Pattern.compile(
            "^(?:" + IPV4_OCTET + "(?:\\." + IPV4_OCTET + "){3}|[0-9A-Fa-f:]*:[0-9A-Fa-f:.]*)(?:/\\d{1,3})?$");

    private final AdvertiserNetworkRepository networkRepository;
    private final Clock clock;

    private volatile Snapshot snapshot = new Snapshot(List.of(), Instant.MIN);

    public PostbackSourceAllowlist(AdvertiserNetworkRepository networkRepository, Clock clock) {
        this.networkRepository = networkRepository;
        this.clock = clock;
    }

    /** {@code true} when {@code remoteIp} is on any network's allowlist. */
    public boolean isAllowlisted(String remoteIp) {
        if (remoteIp == null || remoteIp.isBlank()) {
            return false;
        }
        Snapshot current = snapshot;
        if (current.loadedAt().plus(REFRESH_INTERVAL).isBefore(Instant.now(clock))) {
            current = reload();
        }
        for (IpAddressMatcher matcher : current.matchers()) {
            if (matches(matcher, remoteIp)) {
                return true;
            }
        }
        return false;
    }

    /** Reloads the allowlist from the database (call after any network save). */
    public synchronized Snapshot reload() {
        List<IpAddressMatcher> matchers = new ArrayList<>();
        try {
            for (String entry : networkRepository.findAllAllowedIps()) {
                IpAddressMatcher matcher = toMatcher(entry);
                if (matcher != null) {
                    matchers.add(matcher);
                }
            }
        } catch (RuntimeException ex) {
            // Keep the previous snapshot: failing to bypass only means allowlisted sources are rate limited too
            log.error("Could not reload postback source allowlist, keeping previous snapshot: {}", ex.toString());
            Snapshot previous = snapshot;
            snapshot = new Snapshot(previous.matchers(), Instant.now(clock));
            return snapshot;
        }
        snapshot = new Snapshot(List.copyOf(matchers), Instant.now(clock));
        return snapshot;
    }

    private static IpAddressMatcher toMatcher(String entry) {
        if (entry == null || !LITERAL_IP_OR_CIDR.matcher(entry.trim()).matches()) {
            log.warn("Ignoring non-literal allowlist entry");
            return null;
        }
        try {
            return new IpAddressMatcher(entry.trim());
        } catch (IllegalArgumentException ex) {
            log.warn("Ignoring invalid allowlist entry: {}", ex.getMessage());
            return null;
        }
    }

    private static boolean matches(IpAddressMatcher matcher, String remoteIp) {
        try {
            return matcher.matches(remoteIp);
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }

    /** Immutable view of the loaded matchers. */
    public record Snapshot(List<IpAddressMatcher> matchers, Instant loadedAt) {
    }
}
