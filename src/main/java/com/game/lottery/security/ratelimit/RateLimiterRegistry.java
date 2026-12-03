package com.game.lottery.security.ratelimit;

import com.game.lottery.config.RateLimitProperties.KeyType;
import com.game.lottery.config.RateLimitProperties.Policy;
import com.game.lottery.config.RateLimitProperties;
import com.game.lottery.exception.InternalInvariantException;
import com.game.lottery.exception.RateLimitExceededException;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import io.github.bucket4j.Bucket;
import io.github.bucket4j.ConsumptionProbe;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Metrics;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.UUID;

/**
 * In-memory token buckets per {@code policy:key} (spec 10.3). Per instance only (documented limitation; OTP send
 * caps are durable in the database). Disabled entirely with {@code app.rate-limit.enabled=false}.
 */
@Slf4j
@Component
public class RateLimiterRegistry {

    static final String REJECTED_METRIC = "ratelimit.rejected";
    private static final long MAX_BUCKETS = 100_000;
    private static final Duration BUCKET_IDLE_EXPIRY = Duration.ofMinutes(10);
    private static final double NANOS_PER_SECOND = 1_000_000_000d;

    private final RateLimitProperties properties;
    private final PostbackSourceAllowlist postbackSourceAllowlist;
    private final MeterRegistry meterRegistry;
    private final Cache<String, Bucket> buckets = Caffeine.newBuilder()
            .maximumSize(MAX_BUCKETS)
            .expireAfterAccess(BUCKET_IDLE_EXPIRY)
            .build();

    public RateLimiterRegistry(RateLimitProperties properties, PostbackSourceAllowlist postbackSourceAllowlist,
            ObjectProvider<MeterRegistry> meterRegistry) {
        this.properties = properties;
        this.postbackSourceAllowlist = postbackSourceAllowlist;
        this.meterRegistry = meterRegistry.getIfAvailable(() -> Metrics.globalRegistry);
    }

    /**
     * Consumes one token of {@code policyName} for the caller.
     *
     * @param userId   authenticated user, or {@code null} for anonymous requests (USER policies then key by IP)
     * @param remoteIp {@code request.getRemoteAddr()}
     * @throws RateLimitExceededException when the bucket is empty (429 with {@code Retry-After})
     */
    public void consume(String policyName, UUID userId, String remoteIp) {
        if (!properties.isEnabled()) {
            return;
        }
        Policy policy = properties.getPolicies().get(policyName);
        if (policy == null) {
            // Programming error (typo in @RateLimited); surfaces in the controller tests
            throw new InternalInvariantException("Unknown rate-limit policy: " + policyName);
        }
        if (policy.skipAllowlistedSources() && postbackSourceAllowlist.isAllowlisted(remoteIp)) {
            return;
        }
        String subject = policy.key() == KeyType.USER && userId != null ? userId.toString() : remoteIp;
        Bucket bucket = buckets.get(policyName + ":" + subject, key -> newBucket(policy));
        ConsumptionProbe probe = bucket.tryConsumeAndReturnRemaining(1);
        if (!probe.isConsumed()) {
            meterRegistry.counter(REJECTED_METRIC, "policy", policyName).increment();
            long retryAfterSeconds = (long) Math.ceil(probe.getNanosToWaitForRefill() / NANOS_PER_SECOND);
            log.debug("Rate limit hit policy={} userId={}", policyName, userId);
            throw new RateLimitExceededException(retryAfterSeconds);
        }
    }

    private static Bucket newBucket(Policy policy) {
        return Bucket.builder()
                .addLimit(limit -> limit.capacity(policy.capacity())
                        .refillGreedy(policy.capacity(), policy.refillPeriod()))
                .build();
    }
}
